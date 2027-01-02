package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class FinanceAuthSessionManagerLockStateTest {
    @Test
    fun `isCurrentlyLocked fails closed before hydration and opens once hydrated with lock disabled`() {
        val readStarted = CountDownLatch(1)
        val allowRead = CountDownLatch(1)
        val blockingStore =
            object : FinancePinStore {
                override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                override fun read(): FinancePinRecord {
                    readStarted.countDown()
                    allowRead.await(5, TimeUnit.SECONDS)
                    return FinancePinRecord(financeLockEnabled = false)
                }

                override fun write(record: FinancePinRecord) = Unit

                override fun clear() = Unit
            }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val session =
                FinanceAuthSessionManager(
                    pinStore = blockingStore,
                    pbkdf2Iterations = 10_000,
                    ioDispatcher = executor.asCoroutineDispatcher(),
                )
            assertTrue(readStarted.await(5, TimeUnit.SECONDS))
            assertFalse(session.isAuthStateHydrated.value)
            assertTrue(session.isCurrentlyLocked())

            allowRead.countDown()
            runBlocking { session.awaitHydration() }
            assertTrue(session.isAuthStateHydrated.value)
            assertFalse(session.isFinanceLockEnabled.value)
            assertFalse(session.isCurrentlyLocked())
        } finally {
            allowRead.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `isCurrentlyLocked fails closed on PIN storage read error`() {
        val failingStore =
            object : FinancePinStore {
                override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                override fun read(): FinancePinRecord = throw GeneralSecurityException("Simulated keystore read failure")

                override fun write(record: FinancePinRecord) = Unit

                override fun clear() = Unit
            }
        val session =
            FinanceAuthSessionManager(
                pinStore = failingStore,
                pbkdf2Iterations = 10_000,
            )
        assertTrue(session.isAuthStateHydrated.value)
        assertTrue(session.hasPinStorageReadError.value)
        assertTrue(session.isCurrentlyLocked())
    }

    @Test
    fun `isCurrentlyLocked locks immediately once inactivityTimeoutMillis elapses without prior timer check`() {
        var now = 100_000_000L
        val timeoutMillis = FinanceAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS
        val session =
            FinanceAuthSessionManager(
                clockMillis = { now },
                inactivityTimeoutMillis = timeoutMillis,
                pbkdf2Iterations = 10_000,
            )
        session.configureFinancePin("2468".toCharArray())
        session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)

        assertTrue(session.isFinanceUnlocked.value)
        assertFalse(session.isCurrentlyLocked())

        // Still unlocked 1 ms before deadline.
        now += timeoutMillis - 1L
        assertFalse(session.isCurrentlyLocked())
        assertTrue(session.isFinanceUnlocked.value)

        // Reaching exact deadline immediately enforces timeout and reports locked.
        now += 1L
        assertTrue(session.isCurrentlyLocked())
        assertFalse(session.isFinanceUnlocked.value)
    }
}
