package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.GeneralSecurityException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FinanceAuthAsyncHydrationTest {
    @Test
    fun `configureFinancePin fails closed while auth state is not yet hydrated`() =
        runBlocking {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            val diskRecord =
                FinancePinRecord(
                    financeLockEnabled = true,
                    saltBase64 = "AQIDBAUGBwgJCgsMDQ4PEA==",
                    pinHashBase64 = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
                    pbkdf2Iterations = 10_000,
                    failedAttempts = 2,
                    throttledUntilMillis = 50_000L,
                )
            val store =
                gatedFinanceStore(readStarted, allowRead, writeCount) { diskRecord }
            val executor = Executors.newSingleThreadExecutor { Thread(it, "finance-prehydrate-pin") }
            try {
                val session =
                    FinanceAuthSessionManager(
                        pinStore = store,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertFalse(session.isAuthStateHydrated.value)

                val attemptPin = "9999".toCharArray()
                assertThrows(IllegalStateException::class.java) {
                    session.configureFinancePin(attemptPin)
                }
                assertTrue(attemptPin.all { it == '\u0000' })

                allowRead.countDown()
                withTimeout(5_000L) { session.flushPendingPersistence() }

                assertTrue(session.isAuthStateHydrated.value)
                assertTrue(session.isFinanceLockEnabled.value)
                assertTrue(session.isPinConfigured.value)
                assertEquals(2, session.failedAttempts.value)
                assertEquals(0, writeCount.get())
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }

    @Test
    fun `pre-hydration mutation racing with read exception does not overwrite disk and flush completes`() =
        runBlocking {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            val store =
                gatedFinanceStore(readStarted, allowRead, writeCount) {
                    throw GeneralSecurityException("Simulated Keystore AEAD failure")
                }
            val executor = Executors.newSingleThreadExecutor { Thread(it, "finance-read-error-io") }
            try {
                val session =
                    FinanceAuthSessionManager(
                        pinStore = store,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertFalse(session.isAuthStateHydrated.value)

                session.setFinanceLockEnabled(true)
                allowRead.countDown()
                withTimeout(5_000L) { session.flushPendingPersistence() }

                assertTrue(session.isAuthStateHydrated.value)
                assertTrue(session.hasPinStorageReadError.value)
                assertTrue(session.isPinConfigured.value)
                assertTrue(session.isFinanceLockEnabled.value)
                assertEquals(0, writeCount.get())
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }

    @Test
    fun `pre-hydration mutation racing with corrupted base64 does not overwrite disk and flush completes`() =
        runBlocking {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            val corruptedRecord =
                FinancePinRecord(
                    financeLockEnabled = true,
                    saltBase64 = "!!!not-valid-base64!!!",
                    pinHashBase64 = "also-invalid@@@",
                )
            val store =
                gatedFinanceStore(readStarted, allowRead, writeCount) { corruptedRecord }
            val executor = Executors.newSingleThreadExecutor { Thread(it, "finance-corrupt-b64-io") }
            try {
                val session =
                    FinanceAuthSessionManager(
                        pinStore = store,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertFalse(session.isAuthStateHydrated.value)

                session.setFinanceLockEnabled(true)
                allowRead.countDown()
                withTimeout(5_000L) { session.flushPendingPersistence() }

                assertTrue(session.isAuthStateHydrated.value)
                assertTrue(session.hasPinStorageReadError.value)
                assertTrue(session.isPinConfigured.value)
                assertTrue(session.isFinanceLockEnabled.value)
                assertEquals(0, writeCount.get())
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }

    @Test
    fun `setFinanceLockEnabled fails closed before hydration for disable or unlock`() =
        runBlocking {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            val diskRecord =
                FinancePinRecord(
                    financeLockEnabled = true,
                    saltBase64 = "AQIDBAUGBwgJCgsMDQ4PEA==",
                    pinHashBase64 = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
                    pbkdf2Iterations = 10_000,
                )
            val store = gatedFinanceStore(readStarted, allowRead, writeCount) { diskRecord }
            val executor = Executors.newSingleThreadExecutor { Thread(it, "finance-prehydrate-lock") }
            try {
                val session =
                    FinanceAuthSessionManager(
                        pinStore = store,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertFalse(session.isAuthStateHydrated.value)

                assertThrows(IllegalStateException::class.java) {
                    session.setFinanceLockEnabled(enabled = false)
                }
                assertFalse(session.isFinanceUnlocked.value)

                assertThrows(IllegalStateException::class.java) {
                    session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
                }
                assertFalse(session.isFinanceUnlocked.value)

                allowRead.countDown()
                withTimeout(5_000L) { session.flushPendingPersistence() }

                assertTrue(session.isAuthStateHydrated.value)
                assertTrue(session.isFinanceLockEnabled.value)
                assertFalse(session.isFinanceUnlocked.value)
                assertEquals(0, writeCount.get())
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }

    private fun gatedFinanceStore(
        readStarted: CountDownLatch,
        allowRead: CountDownLatch,
        writeCount: AtomicInteger,
        onRead: () -> FinancePinRecord,
    ): FinancePinStore =
        object : FinancePinStore {
            override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

            override fun read(): FinancePinRecord {
                readStarted.countDown()
                allowRead.await(5, TimeUnit.SECONDS)
                return onRead()
            }

            override fun write(record: FinancePinRecord) {
                writeCount.incrementAndGet()
            }

            override fun clear() = Unit
        }
}
