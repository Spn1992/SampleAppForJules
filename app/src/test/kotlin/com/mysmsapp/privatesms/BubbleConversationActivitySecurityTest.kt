package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.feature.applock.AppLockTestTags
import kotlinx.coroutines.asCoroutineDispatcher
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
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BubbleConversationActivitySecurityTest {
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
    fun `onResume checks inactivity timeout and locks expired session while keeping active session unlocked`() {
        var nowMillis = 10_000L
        val authSession =
            VaultAuthSessionManager(
                clockMillis = { nowMillis },
                inactivityTimeoutMillis = 60_000L,
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
        val lifecycleOwner = TestLifecycleOwner(initialState = Lifecycle.State.STARTED)

        composeRule.setContent {
            MySmsTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    BubbleConversationRootHost(
                        authSessionManager = authSession,
                        securityPreferencesStore = securityStore,
                        biometricAuthenticator = fakeBiometricAuthenticator(),
                        hasTarget = true,
                    ) {
                        Text(
                            text = "Bubble Thread Content",
                            modifier = Modifier.testTag(BUBBLE_CONTENT_TAG),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BUBBLE_CONTENT_TAG).assertIsDisplayed()
        assertTrue(authSession.isAppUnlocked.value)

        // Resume before timeout elapses: session must remain unlocked.
        nowMillis += 30_000L
        composeRule.runOnIdle {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertTrue(authSession.isAppUnlocked.value)
        composeRule.onNodeWithTag(BUBBLE_CONTENT_TAG).assertIsDisplayed()

        // Pause and advance past timeout, then resume: ON_RESUME observer must lock the session.
        composeRule.runOnIdle {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        nowMillis += 30_000L
        composeRule.runOnIdle {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        assertFalse(authSession.isAppUnlocked.value)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag(BUBBLE_CONTENT_TAG).fetchSemanticsNodes().size)
    }

    @Test
    fun `foreground awaitAutoLockDeadline locks unlocked bubble after inactivity timeout elapses`() {
        var nowMillis = 50_000L
        val timeoutMillis = 500L
        val authSession =
            VaultAuthSessionManager(
                clockMillis = { nowMillis },
                inactivityTimeoutMillis = timeoutMillis,
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)

        composeRule.setContent {
            MySmsTheme {
                BubbleConversationRootHost(
                    authSessionManager = authSession,
                    securityPreferencesStore = securityStore,
                    biometricAuthenticator = fakeBiometricAuthenticator(),
                    hasTarget = true,
                ) {
                    Text(
                        text = "Bubble Thread Content",
                        modifier = Modifier.testTag(BUBBLE_CONTENT_TAG),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(authSession.isAppUnlocked.value)
        composeRule.onNodeWithTag(BUBBLE_CONTENT_TAG).assertIsDisplayed()

        // Advance logical clock past timeout and advance Compose virtual clock so awaitAutoLockDeadline wakes.
        nowMillis += timeoutMillis
        composeRule.mainClock.advanceTimeBy(timeoutMillis + 50L)
        composeRule.waitForIdle()

        assertFalse(
            "Foreground awaitAutoLockDeadline must lock the bubble after inactivity timeout",
            authSession.isAppUnlocked.value,
        )
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag(BUBBLE_CONTENT_TAG).fetchSemanticsNodes().size)
    }

    @Test
    fun `flagSecure stays active for wholeAppFlagSecureEnabled and app lock unlocked, and clears when off`() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(false)
            }
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)

        composeRule.setContent {
            MySmsTheme {
                BubbleConversationRootHost(
                    authSessionManager = authSession,
                    securityPreferencesStore = securityStore,
                    biometricAuthenticator = fakeBiometricAuthenticator(),
                    hasTarget = true,
                ) {
                    Text(
                        text = "Non-OTP Bubble Thread",
                        modifier = Modifier.testTag(BUBBLE_CONTENT_TAG),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val window = composeRule.activity.window
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))

        securityStore.setWholeAppFlagSecureEnabled(true)
        composeRule.waitForIdle()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        authSession.setAppLockEnabled(true)
        authSession.unlockAppWithBiometricSuccess()
        composeRule.waitForIdle()
        assertTrue(authSession.isAppLockEnabled.value)
        assertTrue(authSession.isAppUnlocked.value)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        // Disabling wholeAppFlagSecureEnabled must not clear FLAG_SECURE while app lock is enabled & unlocked.
        securityStore.setWholeAppFlagSecureEnabled(false)
        composeRule.waitForIdle()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        // Disabling app lock clears FLAG_SECURE when all protections and OTP detection are off.
        authSession.setAppLockEnabled(false)
        composeRule.waitForIdle()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))
    }

    @Test
    fun `otp flagSecure token protects bubble independently when whole-app settings are off`() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                setAppLockEnabled(false)
            }
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
        var hasOtpInConversation by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                BubbleConversationRootHost(
                    authSessionManager = authSession,
                    securityPreferencesStore = securityStore,
                    biometricAuthenticator = fakeBiometricAuthenticator(),
                    hasTarget = true,
                ) {
                    FlagSecureScreenEffect(enabled = hasOtpInConversation)
                    Text(
                        text = "Bubble Thread",
                        modifier = Modifier.testTag(BUBBLE_CONTENT_TAG),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val window = composeRule.activity.window
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))

        hasOtpInConversation = true
        composeRule.waitForIdle()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        hasOtpInConversation = false
        composeRule.waitForIdle()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))
    }

    @Test
    fun `flagSecure remains active during hydration and when hasPinStorageReadError is true`() {
        val readStarted = CountDownLatch(1)
        val allowRead = CountDownLatch(1)
        val failingGatedStore =
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                override fun read(): VaultPinRecord {
                    readStarted.countDown()
                    allowRead.await(5, TimeUnit.SECONDS)
                    throw IOException("simulated pin store read failure")
                }

                override fun write(record: VaultPinRecord) = Unit

                override fun clear() = Unit
            }
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "bubble-hydration-io") }
        try {
            val authSession =
                VaultAuthSessionManager(
                    pinStore = failingGatedStore,
                    pbkdf2Iterations = 10_000,
                    ioDispatcher = executor.asCoroutineDispatcher(),
                )
            assertTrue(readStarted.await(5, TimeUnit.SECONDS))
            assertFalse(authSession.isAuthStateHydrated.value)

            val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
            composeRule.setContent {
                MySmsTheme {
                    BubbleConversationRootHost(
                        authSessionManager = authSession,
                        securityPreferencesStore = securityStore,
                        biometricAuthenticator = fakeBiometricAuthenticator(),
                        hasTarget = true,
                    ) {
                        Text(
                            text = "Non-OTP Bubble Thread",
                            modifier = Modifier.testTag(BUBBLE_CONTENT_TAG),
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            val window = composeRule.activity.window
            assertTrue(
                "FLAG_SECURE must stay active while auth state is hydrating",
                FlagSecureWindowController.isFlagSecureActive(window),
            )

            // Release read so hydration fails closed with hasPinStorageReadError = true.
            allowRead.countDown()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                authSession.isAuthStateHydrated.value && authSession.hasPinStorageReadError.value
            }
            composeRule.waitForIdle()

            assertTrue(authSession.hasPinStorageReadError.value)
            assertTrue(
                "FLAG_SECURE must remain active when hasPinStorageReadError is true",
                FlagSecureWindowController.isFlagSecureActive(window),
            )
            composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
        } finally {
            allowRead.countDown()
            executor.shutdownNow()
        }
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
                onResult(VaultBiometricAuthResult.Succeeded)
            }
        }

    private class TestLifecycleOwner(
        initialState: Lifecycle.State,
    ) : LifecycleOwner {
        private val registry =
            LifecycleRegistry(this).apply {
                currentState = initialState
            }

        override val lifecycle: Lifecycle
            get() = registry

        fun handleLifecycleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }

    companion object {
        private const val BUBBLE_CONTENT_TAG = "bubble_conversation_test_content"
    }
}
