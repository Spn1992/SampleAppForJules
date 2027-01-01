package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.feature.applock.AppLockTestTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1318AppLockBackgroundGraceTest {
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
    fun `returning within background grace skips AppLockGateOverlay and keeps FLAG_SECURE while expiry locks on ON_RESUME`() {
        var wallNow = 50_000_000L
        var monoNow = 5_000_000L
        val vaultAuth =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallNow },
                inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_5_MIN_MILLIS,
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monoNow },
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
                setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS)
            }
        val lifecycleOwner = BackgroundGraceTestLifecycleOwner(initialState = Lifecycle.State.RESUMED)
        val tracker = AppForegroundActivityTracker()
        val activity = composeRule.activity
        tracker.onActivityStarted(activity)

        mountAppLockGateHost(vaultAuth, lifecycleOwner)
        composeRule.onNodeWithTag(HOST_CONTENT_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertDoesNotExist()

        // Background the last visible activity -> FLAG_SECURE remains active during grace
        backgroundLastActivity(activity, tracker, vaultAuth, lifecycleOwner)
        val hasFlagSecure =
            (composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        assertTrue("FLAG_SECURE must remain active during background grace", hasFlagSecure)
        assertTrue("Whole-App Lock must stay unlocked within 30s grace", vaultAuth.isAppUnlocked.value)

        // Return after 15s (within 30s grace) -> skips AppLockGateOverlay
        wallNow += 15_000L
        monoNow += 15_000L
        resumeActivity(activity, tracker, lifecycleOwner)
        assertTrue(vaultAuth.isAppUnlocked.value)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertDoesNotExist()
        composeRule.onNodeWithTag(HOST_CONTENT_TAG).assertIsDisplayed()

        // Background again and return after 31s (> 30s grace) -> AppLockGateOverlay appears on ON_RESUME
        backgroundLastActivity(activity, tracker, vaultAuth, lifecycleOwner)
        wallNow += 31_000L
        monoNow += 31_000L
        resumeActivity(activity, tracker, lifecycleOwner)
        assertFalse("Whole-App Lock must lock on ON_RESUME after grace expiry", vaultAuth.isAppUnlocked.value)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
    }

    private fun mountAppLockGateHost(
        vaultAuth: VaultAuthSessionManager,
        lifecycleOwner: BackgroundGraceTestLifecycleOwner,
    ) {
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
        composeRule.setContent {
            MySmsTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    AppLockSecurityGateHost(
                        authSessionManager = vaultAuth,
                        securityPreferencesStore = securityStore,
                        biometricAuthenticator = fakeBiometricAuthenticator(),
                        appName = "PrivateSMS",
                        presentation = AppLockGatePresentation.OVERLAY,
                    ) {
                        Text(
                            text = "Unlocked Inbox",
                            modifier = Modifier.testTag(HOST_CONTENT_TAG),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun backgroundLastActivity(
        activity: Activity,
        tracker: AppForegroundActivityTracker,
        vaultAuth: VaultAuthSessionManager,
        lifecycleOwner: BackgroundGraceTestLifecycleOwner,
    ) {
        val bgJob =
            handleActivityStopSessionLock(
                activity = activity,
                foregroundActivityTracker = tracker,
                vaultAuthSessionManager = vaultAuth,
                financeAuthSessionManager = null,
                smsNotificationDispatcherProvider = { null },
            )
        runBlocking { bgJob?.join() }
        composeRule.runOnIdle {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        composeRule.waitForIdle()
    }

    private fun resumeActivity(
        activity: Activity,
        tracker: AppForegroundActivityTracker,
        lifecycleOwner: BackgroundGraceTestLifecycleOwner,
    ) {
        tracker.onActivityStarted(activity)
        composeRule.runOnIdle {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `Private Vault and Finance Passbook lock immediately on background even with 5 min Whole-App Lock grace`() {
        var wallNow = 60_000_000L
        var monoNow = 6_000_000L
        val vaultAuth =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallNow },
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monoNow },
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("7391".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
                setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS)
                unlockVaultWithBiometricSuccess()
            }
        val financeAuth =
            FinanceAuthSessionManager(
                clockMillis = { wallNow },
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockWithBiometricSuccess()
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }

        val tracker = AppForegroundActivityTracker()
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        tracker.onActivityStarted(activity)

        val bgJob =
            handleActivityStopSessionLock(
                activity = activity,
                foregroundActivityTracker = tracker,
                vaultAuthSessionManager = vaultAuth,
                financeAuthSessionManager = financeAuth,
                smsNotificationDispatcherProvider = { null },
            )
        runBlocking { bgJob?.join() }

        assertTrue("Whole-App Lock honors 5 min background grace", vaultAuth.isAppUnlocked.value)
        assertEquals("Private Vault must lock immediately on background", VaultSessionMode.LOCKED, vaultAuth.vaultSessionMode.value)
        assertFalse("Finance Passbook must lock immediately on background", financeAuth.isFinanceUnlocked.value)

        // Manual "Lock app now" clears active Whole-App Lock grace immediately
        val manualJob =
            lockAppSessionsImmediately(
                vaultAuthSessionManager = vaultAuth,
                financeAuthSessionManager = financeAuth,
                smsNotificationDispatcherProvider = { null },
            )
        runBlocking { manualJob?.join() }
        assertFalse("Manual Lock app now must bypass active background grace", vaultAuth.isAppUnlocked.value)
    }

    private fun fakeBiometricAuthenticator(): VaultBiometricAuthenticator =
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

    private class BackgroundGraceTestLifecycleOwner(
        initialState: Lifecycle.State,
    ) : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = initialState }

        override val lifecycle: Lifecycle
            get() = registry

        fun handleLifecycleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }

    companion object {
        private const val HOST_CONTENT_TAG = "wave_n1318_host_content"
    }
}
