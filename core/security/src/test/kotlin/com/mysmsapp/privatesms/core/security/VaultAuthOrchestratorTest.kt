package com.mysmsapp.privatesms.core.security

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultAuthOrchestratorTest {
    private class FakeBiometricAuthenticator(
        var availability: VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE,
        var nextResult: VaultBiometricAuthResult = VaultBiometricAuthResult.Succeeded,
    ) : VaultBiometricAuthenticator {
        var lastActivity: Activity? = null
        var lastRequest: VaultBiometricPromptRequest? = null
        val checkAvailabilityCount = AtomicInteger(0)
        val checkAvailabilityThreads = CopyOnWriteArrayList<String>()

        override fun checkAvailability(
            context: Context,
            allowDeviceCredentialFallback: Boolean,
        ): VaultBiometricAvailability {
            checkAvailabilityCount.incrementAndGet()
            checkAvailabilityThreads.add(Thread.currentThread().name)
            return availability
        }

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
        val emptyWrapper = ContextWrapper(null)
        val selfReferentialWrapper =
            object : ContextWrapper(null) {
                override fun getBaseContext(): Context = this
            }
        assertNull(appContext.findHostActivity())
        assertNull(emptyWrapper.findHostActivity())
        assertNull(selfReferentialWrapper.findHostActivity())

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
            val orchestratorJob = Job()
            val orchestratorScope = CoroutineScope(coroutineContext + orchestratorJob)
            try {
                val orchestrator =
                    VaultAuthOrchestrator(
                        context = activity,
                        scope = orchestratorScope,
                        authSessionManager = session,
                        biometricAuthenticator = biometric,
                        mainDispatcher = Dispatchers.Unconfined,
                        computationDispatcher = Dispatchers.Default,
                    )

                val firstPin = "1234".toCharArray()
                val secondPin = "5678".toCharArray()
                var secondInvoked = false
                val verifyStarted = CompletableDeferred<Unit>()
                val firstCompleted = CompletableDeferred<Unit>()

                orchestrator.submitPin(
                    pin = firstPin,
                    verify = {
                        verifyStarted.complete(Unit)
                        runBlocking { gate.await() }
                        true
                    },
                    onSuccess = { firstCompleted.complete(Unit) },
                    onFailure = { firstCompleted.complete(Unit) },
                )

                withTimeout(5_000L) { verifyStarted.await() }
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
                withTimeout(5_000L) {
                    firstCompleted.await()
                    orchestratorJob.children.toList().forEach { it.join() }
                }
                assertTrue("First PIN must be zeroized in finally", firstPin.all { it == '\u0000' })
                assertFalse(orchestrator.isBusy)
            } finally {
                gate.complete(Unit)
                orchestratorJob.cancel()
            }
        }
    }

    @Test
    fun refreshBiometricAvailability_runsOnIoDispatcher_andCachesAcrossRepeatedReads() {
        val session = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val biometric = FakeBiometricAuthenticator(availability = VaultBiometricAvailability.AVAILABLE)
        val workerName = "vault-biometric-io-test"

        withNamedIoDispatcher(workerName) { ioDispatcher ->
            runBlocking {
                val callerThread = Thread.currentThread().name
                val orchestrator =
                    VaultAuthOrchestrator(
                        context = activity,
                        scope = this,
                        authSessionManager = session,
                        biometricAuthenticator = biometric,
                        mainDispatcher = Dispatchers.Unconfined,
                        computationDispatcher = Dispatchers.Unconfined,
                        ioDispatcher = ioDispatcher,
                    )

                assertNull(orchestrator.biometricAvailability)
                assertFalse(orchestrator.isCachedBiometricAvailable)
                assertEquals(0, biometric.checkAvailabilityCount.get())

                val resolved = orchestrator.refreshBiometricAvailability()
                assertEquals(VaultBiometricAvailability.AVAILABLE, resolved)
                assertEquals(VaultBiometricAvailability.AVAILABLE, orchestrator.biometricAvailability)
                assertTrue(orchestrator.isCachedBiometricAvailable)

                // Repeated cached reads must not trigger additional IPC calls.
                repeat(10) {
                    assertTrue(orchestrator.isCachedBiometricAvailable)
                    assertEquals(VaultBiometricAvailability.AVAILABLE, orchestrator.biometricAvailability)
                }
                assertEquals(1, biometric.checkAvailabilityCount.get())
                assertTrue(biometric.checkAvailabilityThreads.all { it.startsWith(workerName) })
                assertTrue(biometric.checkAvailabilityThreads.none { it == callerThread })
            }
        }
    }

    @Test
    fun rememberBiometricAvailability_cachesAcrossRecompositions_runsOffMain_andRefreshesOnResume() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val biometric = FakeBiometricAuthenticator(availability = VaultBiometricAvailability.NONE_ENROLLED)
        val workerName = "remember-biometric-io-worker"
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)

        withNamedIoDispatcher(workerName) { ioDispatcher ->
            runComposeTest(activity, lifecycleOwner) { triggerRecompose ->
                var observedAvailability: VaultBiometricAvailability? = null
                setContent {
                    val availability by rememberBiometricAvailability(
                        biometricAuthenticator = biometric,
                        allowDeviceCredentialFallback = true,
                        ioDispatcher = ioDispatcher,
                    )
                    observedAvailability = availability
                }

                awaitCondition { observedAvailability == VaultBiometricAvailability.NONE_ENROLLED }
                assertEquals(1, biometric.checkAvailabilityCount.get())
                assertTrue(biometric.checkAvailabilityThreads.all { it.startsWith(workerName) })

                triggerRecompose(5)
                assertEquals(1, biometric.checkAvailabilityCount.get())
                assertEquals(VaultBiometricAvailability.NONE_ENROLLED, observedAvailability)

                biometric.availability = VaultBiometricAvailability.AVAILABLE
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME)
                Snapshot.sendApplyNotifications()

                awaitCondition { observedAvailability == VaultBiometricAvailability.AVAILABLE }
                assertEquals(2, biometric.checkAvailabilityCount.get())
                assertTrue(biometric.checkAvailabilityThreads.all { it.startsWith(workerName) })
            }
        }
    }

    @Test
    fun rememberVaultAuthOrchestrator_cachesAcrossRecompositions_andRefreshesOnResume() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val session = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val biometric = FakeBiometricAuthenticator(availability = VaultBiometricAvailability.AVAILABLE)
        val workerName = "orchestrator-biometric-io-worker"
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)

        withNamedIoDispatcher(workerName) { ioDispatcher ->
            runComposeTest(activity, lifecycleOwner) { triggerRecompose ->
                var observedOrchestrator: VaultAuthOrchestrator? = null
                setContent {
                    observedOrchestrator =
                        rememberVaultAuthOrchestrator(
                            authSessionManager = session,
                            biometricAuthenticator = biometric,
                            mainDispatcher = Dispatchers.Unconfined,
                            ioDispatcher = ioDispatcher,
                        )
                }

                awaitCondition { observedOrchestrator?.biometricAvailability == VaultBiometricAvailability.AVAILABLE }
                assertEquals(1, biometric.checkAvailabilityCount.get())
                assertTrue(observedOrchestrator?.isCachedBiometricAvailable == true)
                assertTrue(biometric.checkAvailabilityThreads.all { it.startsWith(workerName) })

                triggerRecompose(4)
                assertEquals(1, biometric.checkAvailabilityCount.get())

                biometric.availability = VaultBiometricAvailability.NONE_ENROLLED
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_PAUSE)
                lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME)
                Snapshot.sendApplyNotifications()

                awaitCondition { observedOrchestrator?.biometricAvailability == VaultBiometricAvailability.NONE_ENROLLED }
                assertFalse(observedOrchestrator?.isCachedBiometricAvailable == true)
                assertEquals(2, biometric.checkAvailabilityCount.get())
                assertTrue(biometric.checkAvailabilityThreads.all { it.startsWith(workerName) })
            }
        }
    }

    private fun withNamedIoDispatcher(
        workerName: String,
        block: (kotlinx.coroutines.CoroutineDispatcher) -> Unit,
    ) {
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, workerName) }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            block(dispatcher)
        } finally {
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    private fun runComposeTest(
        activity: Activity,
        lifecycleOwner: LifecycleOwner,
        block: suspend ComposeTestScope.(triggerRecompose: suspend (Int) -> Unit) -> Unit,
    ) {
        runBlocking {
            val frameClock = ImmediateFrameClock()
            val recomposer = Recomposer(coroutineContext + frameClock)
            val recomposerJob = launch(frameClock) { recomposer.runRecomposeAndApplyChanges() }
            val composition = Composition(NoOpApplier(), recomposer)
            var recomposeCounter by mutableIntStateOf(0)
            var compositionPasses = 0
            val scope =
                ComposeTestScope { content ->
                    composition.setContent {
                        CompositionLocalProvider(
                            LocalContext provides activity,
                            LocalLifecycleOwner provides lifecycleOwner,
                        ) {
                            val tick = recomposeCounter
                            compositionPasses += 1
                            content()
                            check(tick >= 0)
                        }
                    }
                }
            try {
                scope.block { times ->
                    val passesBefore = compositionPasses
                    repeat(times) {
                        recomposeCounter += 1
                        Snapshot.sendApplyNotifications()
                        yield()
                    }
                    awaitCondition { compositionPasses > passesBefore }
                }
            } finally {
                composition.dispose()
                recomposer.cancel()
                recomposerJob.join()
            }
        }
    }

    private class ComposeTestScope(
        private val setContentImpl: (@androidx.compose.runtime.Composable () -> Unit) -> Unit,
    ) {
        fun setContent(content: @androidx.compose.runtime.Composable () -> Unit) {
            setContentImpl(content)
        }
    }

    private suspend fun awaitCondition(condition: () -> Boolean) {
        withTimeout(5_000L) {
            while (!condition()) {
                Snapshot.sendApplyNotifications()
                yield()
            }
        }
    }

    private class TestLifecycleOwner(
        initialState: Lifecycle.State,
    ) : LifecycleOwner {
        private val registry =
            LifecycleRegistry.createUnsafe(this).apply {
                currentState = initialState
            }

        override val lifecycle: Lifecycle
            get() = registry

        fun handleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }

    private class NoOpApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(
            index: Int,
            instance: Unit,
        ) = Unit

        override fun insertBottomUp(
            index: Int,
            instance: Unit,
        ) = Unit

        override fun remove(
            index: Int,
            count: Int,
        ) = Unit

        override fun move(
            from: Int,
            to: Int,
            count: Int,
        ) = Unit

        override fun onClear() = Unit
    }

    private class ImmediateFrameClock : MonotonicFrameClock {
        private var frameNanos = 0L

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            yield()
            frameNanos += 16_000_000L
            return onFrame(frameNanos)
        }
    }
}
