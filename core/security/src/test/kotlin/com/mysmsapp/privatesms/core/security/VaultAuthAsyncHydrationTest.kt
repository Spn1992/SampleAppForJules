package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class VaultAuthAsyncHydrationTest {
    @TempDir
    lateinit var tempDir: File

    private fun testWrappingKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `pre-hydration mutation preserves newer user action while merging non-mutated disk fields`() =
        runBlocking {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val diskRecord =
                VaultPinRecord(
                    saltBase64 = "AQIDBAUGBwgJCgsMDQ4PEA==",
                    pinHashBase64 = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
                    pbkdf2Iterations = 10_000,
                    failedAttempts = 3,
                    throttledUntilMillis = 50_000L,
                    appLockEnabled = true,
                )
            val store =
                ThreadRecordingDelayedVaultPinStore(
                    initialRecord = diskRecord,
                    delayMillis = 0L,
                    readStartedLatch = readStarted,
                    allowReadLatch = allowRead,
                )
            val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "vault-merge-io") }
            try {
                val session =
                    VaultAuthSessionManager(
                        pinStore = store,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertFalse(session.isAuthStateHydrated.value)

                // Mutate appLockEnabled before hydration completes
                session.setAppLockEnabled(false)
                assertFalse(session.isAppLockEnabled.value)

                // Release hydration and flush merged state
                allowRead.countDown()
                session.flushPendingPersistence()

                assertTrue(session.isAuthStateHydrated.value)
                assertFalse(session.isAppLockEnabled.value)
                assertTrue(session.isPinConfigured.value)
                assertEquals(3, session.failedAttempts.value)
                assertFalse(store.latestRecord().appLockEnabled)
                assertEquals(diskRecord.pinHashBase64, store.latestRecord().pinHashBase64)
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }

    @Test
    fun `async KeystoreVaultPinStore persistence survives restarts after flushPendingPersistence`() =
        runBlocking {
            val wrappingKey = testWrappingKey()
            var now = 40_000_000L
            val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "vault-restart-io") }
            try {
                val dispatcher = executor.asCoroutineDispatcher()
                val session1 =
                    VaultAuthSessionManager(
                        pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                        clockMillis = { now },
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = dispatcher,
                    )
                session1.awaitHydration()
                session1.unlockVaultWithBiometricSuccess()
                session1.configureVaultPin("7391".toCharArray())
                session1.setAppLockEnabled(true)
                session1.lockSession()
                assertFalse(session1.unlockVaultWithPin("0000".toCharArray()))
                session1.flushPendingPersistence()

                val session2 =
                    VaultAuthSessionManager(
                        pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                        clockMillis = { now },
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = dispatcher,
                    )
                session2.awaitHydration()
                assertTrue(session2.isPinConfigured.value)
                assertTrue(session2.isAppLockEnabled.value)
                assertEquals(1, session2.failedAttempts.value)
                assertTrue(session2.isThrottled(now))

                now += 3_000L
                assertTrue(session2.unlockVaultWithPin("7391".toCharArray()))
                session2.flushPendingPersistence()
                assertEquals(0, session2.failedAttempts.value)
            } finally {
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
                gatedVaultStore(readStarted, allowRead, writeCount) {
                    throw IOException("Simulated Keystore AEAD failure")
                }
            val executor = Executors.newSingleThreadExecutor { Thread(it, "vault-read-error-io") }
            try {
                val session =
                    VaultAuthSessionManager(
                        pinStore = store,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertFalse(session.isAuthStateHydrated.value)

                session.setAppLockEnabled(false)
                allowRead.countDown()
                withTimeout(5_000L) { session.flushPendingPersistence() }

                assertTrue(session.isAuthStateHydrated.value)
                assertTrue(session.hasPinStorageReadError.value)
                assertTrue(session.isPinConfigured.value)
                assertTrue(session.isAppLockEnabled.value)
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
                VaultPinRecord(
                    saltBase64 = "!!!not-valid-base64!!!",
                    pinHashBase64 = "also-invalid@@@",
                    appLockEnabled = true,
                )
            val store =
                gatedVaultStore(readStarted, allowRead, writeCount) { corruptedRecord }
            val executor = Executors.newSingleThreadExecutor { Thread(it, "vault-corrupt-b64-io") }
            try {
                val session =
                    VaultAuthSessionManager(
                        pinStore = store,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertFalse(session.isAuthStateHydrated.value)

                session.setAppLockEnabled(false)
                allowRead.countDown()
                withTimeout(5_000L) { session.flushPendingPersistence() }

                assertTrue(session.isAuthStateHydrated.value)
                assertTrue(session.hasPinStorageReadError.value)
                assertTrue(session.isPinConfigured.value)
                assertTrue(session.isAppLockEnabled.value)
                assertEquals(0, writeCount.get())
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }

    @Test
    fun `whole-app lock fails closed on storage read exception and enforces timeout after biometric recovery`() =
        runBlocking {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            var now = 10_000_000L
            val store =
                gatedVaultStore(readStarted, allowRead, writeCount) {
                    throw IOException("Simulated Keystore AEAD failure")
                }
            val executor = Executors.newSingleThreadExecutor { Thread(it, "vault-applock-read-err-io") }
            try {
                val session =
                    VaultAuthSessionManager(
                        pinStore = store,
                        clockMillis = { now },
                        inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                allowRead.countDown()
                withTimeout(5_000L) { session.awaitHydration() }

                assertTrue(session.isAuthStateHydrated.value)
                assertTrue(session.hasPinStorageReadError.value)
                assertTrue(session.isPinConfigured.value)
                assertTrue(session.isAppLockEnabled.value)
                assertFalse(session.isAppUnlocked.value)

                // Biometric recovery unlocks app session while keeping read-error lock enforcement active
                session.unlockAppWithBiometricSuccess()
                assertTrue(session.isAppUnlocked.value)
                assertTrue(session.isAppLockEnabled.value)

                // Inactivity timeout re-locks app via checkAppLockAutoLockOnTimeout
                now += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS
                session.checkAppLockAutoLockOnTimeout()
                assertFalse(session.isAppUnlocked.value)

                // Inactivity timeout also re-locks app via onAppUserInteraction
                session.unlockAppWithBiometricSuccess()
                assertTrue(session.isAppUnlocked.value)
                now += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS + 1L
                session.onAppUserInteraction()
                assertFalse(session.isAppUnlocked.value)
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }

    @Test
    fun `whole-app lock fails closed on corrupted base64 even when record flag is false`() =
        runBlocking {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            val corruptedRecord =
                VaultPinRecord(
                    saltBase64 = "!!!invalid-salt!!!",
                    pinHashBase64 = "!!!invalid-hash!!!",
                    appLockEnabled = false,
                )
            val store = gatedVaultStore(readStarted, allowRead, writeCount) { corruptedRecord }
            val executor = Executors.newSingleThreadExecutor { Thread(it, "vault-applock-corrupt-io") }
            try {
                val session =
                    VaultAuthSessionManager(
                        pinStore = store,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                allowRead.countDown()
                withTimeout(5_000L) { session.awaitHydration() }

                assertTrue(session.isAuthStateHydrated.value)
                assertTrue(session.hasPinStorageReadError.value)
                assertTrue(session.isPinConfigured.value)
                assertTrue(session.isAppLockEnabled.value)
                assertFalse(session.isAppUnlocked.value)
                assertEquals(0, writeCount.get())
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }

    private fun gatedVaultStore(
        readStarted: CountDownLatch,
        allowRead: CountDownLatch,
        writeCount: AtomicInteger,
        onRead: () -> VaultPinRecord,
    ): VaultPinStore =
        object : VaultPinStore {
            override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

            override fun read(): VaultPinRecord {
                readStarted.countDown()
                allowRead.await(5, TimeUnit.SECONDS)
                return onRead()
            }

            override fun write(record: VaultPinRecord) {
                writeCount.incrementAndGet()
            }

            override fun clear() = Unit
        }
}
