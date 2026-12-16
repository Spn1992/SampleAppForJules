package com.mysmsapp.privatesms.core.security

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultAuthOrchestratorTest {
    private class FakeBiometricAuthenticator(
        var availability: VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE,
        var nextResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Succeeded,
    ) : VaultBiometricAuthenticator {
        var lastActivity: Activity? = null
        var lastRequest: VaultBiometricPromptRequest? = null

        override fun checkAvailability(
            context: Context,
            allowDeviceCredentialFallback: Boolean,
        ): VaultBiometricAvailability = availability

        override fun authenticate(
            activity: Activity,
            request: VaultBiometricPromptRequest,
            onResult: (VaultBiometricAuthResult) -> Unit,
        ) {
            lastActivity = activity
            lastRequest = request
            onResult(nextResult)
        }
    }

    @Test
    fun findHostActivity_unwrapsNestedContextWrappers_andReturnsNullForApplicationContext() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        assertNull(appContext.findHostActivity())

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val wrapped = ContextWrapper(ContextWrapper(activity))
        assertSame(activity, activity.findHostActivity())
        assertSame(activity, wrapped.findHostActivity())
    }

    @Test
    fun authenticateWithBiometrics_dispatchesActivityUnavailable_andAllResultBranches() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val session = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val biometric = FakeBiometricAuthenticator()

        runBlocking {
            val appOrchestrator =
                VaultAuthOrchestrator(
                    context = appContext,
                    scope = this,
                    authSessionManager = session,
                    biometricAuthenticator = biometric,
                    mainDispatcher = Dispatchers.Unconfined,
                    computationDispatcher = Dispatchers.Unconfined,
                )
            var unavailableCalled = false
            var resultReceived: VaultBiometricAuthResult? = null
            val request = VaultBiometricPromptRequest(title = "Unlock", subtitle = "Verify identity", negativeButtonText = "Use Vault PIN")
            appOrchestrator.authenticateWithBiometrics(
                request = request,
                onActivityUnavailable = { unavailableCalled = true },
                onResult = { resultReceived = it },
            )
            assertTrue(unavailableCalled)
            assertNull(resultReceived)

            // With explicitActivity override, biometric prompt executes even from application context
            val explicitOrchestrator =
                VaultAuthOrchestrator(
                    context = appContext,
                    scope = this,
                    authSessionManager = session,
                    biometricAuthenticator = biometric,
                    mainDispatcher = Dispatchers.Unconfined,
                    computationDispatcher = Dispatchers.Unconfined,
                    explicitActivity = activity,
                )
            listOf(
                VaultBiometricAuthResult.Succeeded,
                VaultBiometricAuthResult.Cancelled,
                VaultBiometricAuthResult.Unavailable,
                VaultBiometricAuthResult.Failed(7, "Lockout"),
            ).forEach { expected ->
                biometric.nextResult = expected
                var actual: VaultBiometricAuthResult? = null
                explicitOrchestrator.authenticateWithBiometrics(
                    request = request,
                    onActivityUnavailable = { throw AssertionError("Should not be unavailable") },
                    onResult = { actual = it },
                )
                assertSame(activity, biometric.lastActivity)
                assertEquals(expected, actual)
            }
        }
    }

    @Test
    fun submitPin_andConfigurePin_zeroizePinOnSuccessFailureAndBusyRejection_andUpdateThrottle() {
        var nowMillis = 1_000_000L
        val session =
            VaultAuthSessionManager(
                clockMillis = { nowMillis },
                pbkdf2Iterations = 10_000,
            )
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val biometric = FakeBiometricAuthenticator()

        runBlocking {
            val orchestrator =
                VaultAuthOrchestrator(
                    context = activity,
                    scope = this,
                    authSessionManager = session,
                    biometricAuthenticator = biometric,
                    clockMillis = { nowMillis },
                    mainDispatcher = Dispatchers.Unconfined,
                    computationDispatcher = Dispatchers.Unconfined,
                )

            // 1. Configure PIN (initial bootstrap) -> zeroizes pin
            val initialPin = "2580".toCharArray()
            var configured = false
            orchestrator.configurePin(
                pin = initialPin,
                hasExistingProtectedVaultItems = false,
                onSuccess = { configured = true },
                onFailure = { throw AssertionError("Unexpected failure: $it") },
            )
            assertTrue(configured)
            assertTrue("PIN must be zeroized after configurePin success", initialPin.all { it == '\u0000' })
            assertFalse(orchestrator.isBusy)

            // 2. Submit correct PIN -> succeeds and zeroizes
            val goodPin = "2580".toCharArray()
            var unlockSucceeded = false
            orchestrator.submitPin(
                pin = goodPin,
                verify = session::verifyPinForAction,
                onSuccess = { unlockSucceeded = true },
                onFailure = { throw AssertionError("Expected PIN match") },
            )
            assertTrue(unlockSucceeded)
            assertTrue("PIN must be zeroized after submitPin success", goodPin.all { it == '\u0000' })

            // 3. Submit wrong PIN repeatedly to trigger lockout throttle and verify zeroization + countdown
            repeat(5) {
                val wrongPin = "9999".toCharArray()
                var failed = false
                orchestrator.submitPin(
                    pin = wrongPin,
                    verify = session::verifyPinForAction,
                    onSuccess = { throw AssertionError("Expected PIN failure") },
                    onFailure = { failed = true },
                )
                assertTrue(failed)
                assertTrue("PIN must be zeroized after submitPin failure", wrongPin.all { it == '\u0000' })
            }
            assertTrue("Throttle seconds must be positive after 5 failures", orchestrator.remainingThrottleSeconds > 0L)

            // Advance clock past lockout and refresh
            nowMillis += 120_000L
            assertEquals(0L, orchestrator.refreshThrottleSeconds())
            assertEquals(0L, orchestrator.remainingThrottleSeconds)
        }
    }

    @Test
    fun submitPin_rejectsConcurrentCallWhenBusy_andStillZeroizesSecondPin() {
        val session = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val biometric = FakeBiometricAuthenticator()
        val gate = CompletableDeferred<Unit>()

        runBlocking {
            val orchestrator =
                VaultAuthOrchestrator(
                    context = activity,
                    scope = this,
                    authSessionManager = session,
                    biometricAuthenticator = biometric,
                    mainDispatcher = Dispatchers.Unconfined,
                    computationDispatcher = Dispatchers.Default,
                )

            val firstPin = "1234".toCharArray()
            val secondPin = "5678".toCharArray()
            var secondInvoked = false
            val firstCompleted = CompletableDeferred<Unit>()

            orchestrator.submitPin(
                pin = firstPin,
                verify = {
                    runBlocking { gate.await() }
                    true
                },
                onSuccess = { firstCompleted.complete(Unit) },
                onFailure = { firstCompleted.complete(Unit) },
            )

            assertTrue(orchestrator.isBusy)
            orchestrator.submitPin(
                pin = secondPin,
                verify = {
                    secondInvoked = true
                    true
                },
                onSuccess = { secondInvoked = true },
                onFailure = { secondInvoked = true },
            )

            assertFalse("Second concurrent PIN attempt must be ignored while busy", secondInvoked)
            assertTrue("Rejected PIN must still be zeroized immediately", secondPin.all { it == '\u0000' })

            gate.complete(Unit)
            firstCompleted.await()
            assertTrue("First PIN must be zeroized in finally", firstPin.all { it == '\u0000' })
            assertFalse(orchestrator.isBusy)
        }
    }
}
