package com.mysmsapp.privatesms.feature.applock

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.SavedStateHandle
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1302AppLockStateAndGuardsTest {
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
    fun pendingDisableBiometric_completesAutomaticallyAfterPinSetup_withSingleConfirmation() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric =
            createFakeBiometric(
                availabilityProvider = { VaultBiometricAvailability.AVAILABLE },
                resultProvider = { VaultBiometricAuthResult.Succeeded },
            )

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

        assertTrue(authSession.isBiometricUnlockEnabled.value)
        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()

        enterPinAndSubmit("7391")
        enterPinAndSubmit("7391")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            authSession.isPinConfigured.value && !authSession.isBiometricUnlockEnabled.value
        }
        composeRule.waitForIdle()

        assertTrue(authSession.isPinConfigured.value)
        assertFalse(authSession.isBiometricUnlockEnabled.value)
        composeRule
            .onNodeWithText("Vault PIN saved and biometric unlock disabled. App Lock now requires your Vault PIN.")
            .assertIsDisplayed()
    }

    @Test
    fun pendingDisableBiometric_clearsWhenPinSetupCancelled_soLaterPinSetupKeepsBiometricsEnabled() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric =
            createFakeBiometric(
                availabilityProvider = { VaultBiometricAvailability.AVAILABLE },
                resultProvider = { VaultBiometricAuthResult.Succeeded },
            )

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

        // Start disable biometric without PIN, then cancel PIN setup
        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("close_vault_pin_sheet_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(authSession.isBiometricUnlockEnabled.value)

        // Later set up Vault PIN normally -> biometric unlock must remain enabled
        composeRule.onNodeWithTag(AppLockTestTags.SETUP_PIN_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        enterPinAndSubmit("7391")
        enterPinAndSubmit("7391")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.isPinConfigured.value }
        composeRule.waitForIdle()

        assertTrue(authSession.isPinConfigured.value)
        assertTrue(authSession.isBiometricUnlockEnabled.value)
        composeRule
            .onNodeWithText("Vault PIN saved for App Lock and Private Vault.")
            .assertIsDisplayed()
    }

    @Test
    fun reEnableBiometrics_requiresPinWhenAppLockEnabled_andIsImmediateWhenDisabled() {
        var now = 50_000_000L
        val authSession =
            VaultAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(true)
                setBiometricUnlockEnabled(false)
                lockSession()
            }
        val fakeBiometric =
            createFakeBiometric(
                availabilityProvider = { VaultBiometricAvailability.AVAILABLE },
                resultProvider = { VaultBiometricAuthResult.Succeeded },
            )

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

        // While App Lock is enabled, tapping biometric switch opens PIN verification sheet
        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertFalse(authSession.isBiometricUnlockEnabled.value)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithText("Enter your Vault PIN to re-enable biometric unlock for App Lock.")
            .assertIsDisplayed()

        // Wrong PIN keeps biometrics disabled
        enterPinAndSubmit("1111")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.failedAttempts.value == 1 }
        assertFalse(authSession.isBiometricUnlockEnabled.value)

        // Advance past throttle and submit valid PIN -> re-enables biometric unlock
        now += 3_000L
        composeRule.waitUntil(timeoutMillis = 5_000L) { !authSession.isThrottled(now) }
        enterPinAndSubmit("7391")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.isBiometricUnlockEnabled.value }
        composeRule.waitForIdle()
        assertTrue(authSession.isBiometricUnlockEnabled.value)

        // Even when App Lock is disabled, re-enabling biometrics with a configured PIN requires PIN verification
        authSession.unlockAppWithBiometricSuccess()
        authSession.setAppLockEnabled(false)
        authSession.setBiometricUnlockEnabled(false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).performClick()
        composeRule.waitForIdle()
        assertFalse(authSession.isBiometricUnlockEnabled.value)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        enterPinAndSubmit("7391")
        composeRule.waitUntil(timeoutMillis = 5_000L) { authSession.isBiometricUnlockEnabled.value }
        composeRule.waitForIdle()
        assertTrue(authSession.isBiometricUnlockEnabled.value)
        assertFalse(authSession.isUnlocked.value)
    }

    @Test
    fun appLockRoute_preservesPinSheetPromptErrorAndFeedbackAcrossRestoredViewModel() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(true)
                lockSession()
            }
        val fakeBiometric =
            createFakeBiometric(
                availabilityProvider = { VaultBiometricAvailability.AVAILABLE },
                resultProvider = { VaultBiometricAuthResult.Unavailable },
            )
        val initialHandle = SavedStateHandle()
        var currentViewModel by mutableStateOf(AppLockViewModel(initialHandle))
        var generation by mutableIntStateOf(0)

        composeRule.setContent {
            MySmsTheme {
                androidx.compose.runtime.key(generation) {
                    AppLockRoute(
                        authSessionManager = authSession,
                        biometricAuthenticator = fakeBiometric,
                        onBackClick = {},
                        viewModel = currentViewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Trigger DISABLE_APP_LOCK PIN fallback with prompt + wrong PIN error
        composeRule.onNodeWithTag(AppLockTestTags.SWITCH).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        enterPinAndSubmit("1111")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            currentViewModel.routeUiState.value.pinError != null
        }

        // Simulate rotation / process death restoring from SavedStateHandle
        val snapshot = initialHandle.keys().associateWith { key -> initialHandle.get<Any?>(key) }
        currentViewModel = AppLockViewModel(SavedStateHandle(snapshot))
        generation += 1
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithText("Biometrics unavailable. Enter your Vault PIN to disable App Lock.")
            .assertIsDisplayed()
        assertEquals(AppLockPinSheetPurpose.DISABLE_APP_LOCK, currentViewModel.routeUiState.value.activePinPurpose)
        assertTrue(currentViewModel.routeUiState.value.pinError != null)
    }

    @Test
    fun appLockGateOverlay_preservesPinSheetAndDoesNotReTriggerAutoPromptAcrossRotation() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("2468".toCharArray())
                setAppLockEnabled(true)
                lockSession()
            }
        var biometricPromptCount = 0
        val fakeBiometric =
            createFakeBiometric(
                availabilityProvider = { VaultBiometricAvailability.AVAILABLE },
                resultProvider = { VaultBiometricAuthResult.Cancelled },
                onAuthenticate = { biometricPromptCount += 1 },
            )
        val initialHandle = SavedStateHandle()
        var currentViewModel by mutableStateOf(AppLockViewModel(initialHandle))
        var generation by mutableIntStateOf(0)

        composeRule.setContent {
            MySmsTheme {
                androidx.compose.runtime.key(generation) {
                    AppLockGateOverlay(
                        authSessionManager = authSession,
                        biometricAuthenticator = fakeBiometric,
                        appName = "PrivateSMS",
                        viewModel = currentViewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, biometricPromptCount)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_PIN_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()

        // Simulate rotation / process death restoring from SavedStateHandle
        val snapshot = initialHandle.keys().associateWith { key -> initialHandle.get<Any?>(key) }
        currentViewModel = AppLockViewModel(SavedStateHandle(snapshot))
        generation += 1
        composeRule.waitForIdle()

        assertEquals("Auto-prompt must not re-trigger after rotation", 1, biometricPromptCount)
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()
    }

    @Test
    fun appLockScreen_reservesStableLayoutHeightWhileBiometricAvailabilityIsNull() {
        var availability by mutableStateOf<VaultBiometricAvailability?>(null)

        composeRule.setContent {
            MySmsTheme {
                AppLockScreen(
                    isAppLockEnabled = false,
                    isPinConfigured = true,
                    feedbackMessage = null,
                    onBackClick = {},
                    onToggleAppLock = {},
                    onSetupPinClick = {},
                    isBiometricAvailable = availability == VaultBiometricAvailability.AVAILABLE,
                    biometricAvailability = availability,
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(0, composeRule.onAllNodesWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).fetchSemanticsNodes().size)
        val timeoutTopLoading =
            composeRule
                .onNodeWithTag(AppLockTestTags.TIMEOUT_CARD)
                .fetchSemanticsNode()
                .boundsInRoot.top
        val setupPinTopLoading =
            composeRule
                .onNodeWithTag(AppLockTestTags.SETUP_PIN_BUTTON)
                .fetchSemanticsNode()
                .boundsInRoot.top

        availability = VaultBiometricAvailability.AVAILABLE
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.BIOMETRIC_UNLOCK_SWITCH).assertIsDisplayed()
        val timeoutTopResolved =
            composeRule
                .onNodeWithTag(AppLockTestTags.TIMEOUT_CARD)
                .fetchSemanticsNode()
                .boundsInRoot.top
        val setupPinTopResolved =
            composeRule
                .onNodeWithTag(AppLockTestTags.SETUP_PIN_BUTTON)
                .fetchSemanticsNode()
                .boundsInRoot.top

        assertEquals("Timeout card must not shift vertically when biometrics resolve", timeoutTopLoading, timeoutTopResolved, 0.5f)
        assertEquals("PIN card must not shift vertically when biometrics resolve", setupPinTopLoading, setupPinTopResolved, 0.5f)
    }

    @Test
    fun appLockGateOverlay_biometricOnlyLockout_showsRecoveryInstructionsAndRetryRecovers() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                setAppLockEnabled(true)
                lockSession()
            }
        var availability = VaultBiometricAvailability.NONE_ENROLLED
        var authResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Unavailable
        var availabilityChecks = 0
        val fakeBiometric =
            createFakeBiometric(
                availabilityProvider = {
                    availabilityChecks += 1
                    availability
                },
                resultProvider = { authResult },
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                AppLockGateOverlay(
                    authSessionManager = authSession,
                    biometricAuthenticator = fakeBiometric,
                    appName = "PrivateSMS",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AppLockTestTags.GATE_FEEDBACK).assertIsDisplayed()
        composeRule.onNodeWithText("Android Settings", substring = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag(AppLockTestTags.GATE_RETRY_AVAILABILITY_BTN)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        captureLatestDialogScreenshot(File("/tmp/applock_gate_lockout_recovery.png"))

        // User re-enables biometrics in Android Settings and taps Retry availability check
        val checksBeforeRetry = availabilityChecks
        availability = VaultBiometricAvailability.AVAILABLE
        authResult = VaultBiometricAuthResult.Succeeded
        composeRule.onNodeWithTag(AppLockTestTags.GATE_RETRY_AVAILABILITY_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            availabilityChecks > checksBeforeRetry && authSession.isAppUnlocked.value
        }
        composeRule.waitForIdle()

        assertTrue(authSession.isAppUnlocked.value)
    }

    private fun enterPinAndSubmit(pin: String) {
        pin.forEach { digit ->
            composeRule.onNodeWithTag("vault_pin_key_$digit").performScrollTo().performClick()
        }
        composeRule.onNodeWithTag("vault_pin_submit_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun createFakeBiometric(
        availabilityProvider: () -> VaultBiometricAvailability,
        resultProvider: () -> VaultBiometricAuthResult,
        onAuthenticate: () -> Unit = {},
    ): VaultBiometricAuthenticator =
        object : VaultBiometricAuthenticator {
            override fun checkAvailability(
                context: Context,
                allowDeviceCredentialFallback: Boolean,
            ): VaultBiometricAvailability = availabilityProvider()

            override fun authenticate(
                activity: Activity,
                request: VaultBiometricPromptRequest,
                onResult: (VaultBiometricAuthResult) -> Unit,
            ) {
                onAuthenticate()
                onResult(resultProvider())
            }
        }

    private fun captureLatestDialogScreenshot(targetFile: File) {
        composeRule.waitForIdle()
        val dialogDecorView = ShadowDialog.getLatestDialog()?.window?.decorView ?: return
        if (dialogDecorView.width <= 0 || dialogDecorView.height <= 0) return
        val bitmap = Bitmap.createBitmap(dialogDecorView.width, dialogDecorView.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        dialogDecorView.draw(canvas)
        FileOutputStream(targetFile).use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        bitmap.recycle()
    }
}
