package com.mysmsapp.privatesms.core.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CoroutineSafetyTest {
    @Test
    fun `runSuspendCatching returns success value when block succeeds`() {
        val result = runSuspendCatching { 42 }

        assertTrue(result.isSuccess)
        assertEquals(42, result.getOrNull())
    }

    @Test
    fun `runSuspendCatching captures IOException and RuntimeException as failure`() {
        val ioFailure = IOException("disk unavailable")
        val ioResult = runSuspendCatching<Unit> { throw ioFailure }
        assertTrue(ioResult.isFailure)
        assertSame(ioFailure, ioResult.exceptionOrNull())

        val runtimeFailure = IllegalStateException("transient failure")
        val runtimeResult = runSuspendCatching<Unit> { throw runtimeFailure }
        assertTrue(runtimeResult.isFailure)
        assertSame(runtimeFailure, runtimeResult.exceptionOrNull())
    }

    @Test(expected = CancellationException::class)
    fun `runSuspendCatching rethrows CancellationException`() {
        runSuspendCatching<Unit> {
            throw CancellationException("cancelled")
        }
    }

    @Test(expected = AssertionError::class)
    fun `runSuspendCatching does not catch Error subclasses`() {
        runSuspendCatching<Unit> {
            throw AssertionError("fatal error")
        }
    }

    @Test
    fun `runSuspendCatching rethrows CancellationException from suspending work`() =
        runTest {
            var caughtInFailureHandler = false
            var finallyExecuted = false
            val started = CompletableDeferred<Unit>()

            val job =
                launchGuarded(
                    onError = { caughtInFailureHandler = true },
                ) {
                    try {
                        runSuspendCatching {
                            started.complete(Unit)
                            awaitCancellation()
                        }
                    } finally {
                        finallyExecuted = true
                    }
                }

            started.await()
            job.cancelAndJoin()

            assertTrue("Expected finally block to run on cancellation", finallyExecuted)
            assertFalse("CancellationException must not trigger onError", caughtInFailureHandler)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `launchGuarded routes IOException and RuntimeException to onError without crashing scope`() =
        runTest {
            val captured = mutableListOf<Throwable>()
            val ioError = IOException("storage offline")
            val runtimeError = RuntimeException("db locked")

            val first =
                launchGuarded(onError = { captured += it }) {
                    throw ioError
                }
            val second =
                launchGuarded(onError = { captured += it }) {
                    throw runtimeError
                }
            advanceUntilIdle()

            assertTrue(first.isCompleted)
            assertTrue(second.isCompleted)
            assertEquals(listOf<Throwable>(ioError, runtimeError), captured)
        }

    @Test
    fun `launchGuarded contains non-cancellation failure when onError is null`() =
        runTest {
            var uncaught: Throwable? = null
            val handler = CoroutineExceptionHandler { _, throwable -> uncaught = throwable }
            val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob() + handler)

            val job =
                scope.launchGuarded {
                    throw IOException("transient failure")
                }
            job.join()

            assertNull("Expected non-cancellation exception to be contained", uncaught)
            assertTrue(job.isCompleted)
            assertFalse(job.isCancelled)
        }

    @Test
    fun `launchGuarded does not catch Error subclasses`() =
        runTest {
            var onErrorCalled = false
            var uncaught: Throwable? = null
            val fatal = AssertionError("boom")
            val handler = CoroutineExceptionHandler { _, throwable -> uncaught = throwable }
            val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob() + handler)

            val job =
                scope.launchGuarded(
                    onError = { onErrorCalled = true },
                ) {
                    throw fatal
                }
            job.join()

            assertFalse("Error subclasses must not be routed to onError", onErrorCalled)
            assertSame("Error subclasses must propagate to uncaught handler", fatal, uncaught)
        }
}
