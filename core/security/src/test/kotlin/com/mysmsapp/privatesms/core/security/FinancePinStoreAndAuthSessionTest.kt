package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class FinancePinStoreAndAuthSessionTest {
    @TempDir
    lateinit var tempDir: File

    private fun testWrappingKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `finance pin wrapping key policy enforces non-biometric AES-256-GCM invariant`() {
        val policy = FinancePinKeyPolicy()
        assertFalse(policy.userAuthenticationRequired)
        assertEquals(256, policy.keySizeBits)
        assertEquals(128, policy.gcmTagLengthBits)
        assertTrue(policy.preferStrongBoxWhenAvailable)

        assertThrows(IllegalArgumentException::class.java) {
            FinancePinKeyPolicy(userAuthenticationRequired = true)
        }
    }

    private fun newPersistedSession(
        wrappingKey: SecretKey,
        clock: () -> Long,
    ): FinanceAuthSessionManager =
        FinanceAuthSessionManager(
            pinStore = KeystoreFinancePinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
            clockMillis = clock,
            inactivityTimeoutMillis = 5L * 60L * 1000L,
            pbkdf2Iterations = 20_000,
        )

    @Test
    fun `persisted finance lock and PIN survive restarts with progressive throttling`() {
        val wrappingKey = testWrappingKey()
        var now = 30_000_000L

        val session1 = newPersistedSession(wrappingKey) { now }
        assertFalse(session1.isFinanceLockEnabled.value)
        assertFalse(session1.isPinConfigured.value)

        val pinBuffer = "619402".toCharArray()
        session1.configureFinancePin(pinBuffer)
        assertTrue(session1.isPinConfigured.value)
        assertTrue(pinBuffer.all { it == '\u0000' })

        session1.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        assertTrue(session1.isFinanceLockEnabled.value)
        assertTrue(session1.isFinanceUnlocked.value)

        val keysetFile = File(tempDir, KeystoreFinancePinStore.WRAPPED_KEYSET_FILE_NAME)
        val stateFile = File(tempDir, KeystoreFinancePinStore.ENCRYPTED_STATE_FILE_NAME)
        assertTrue(keysetFile.exists())
        assertTrue(stateFile.exists())
        assertFalse(String(stateFile.readBytes(), StandardCharsets.UTF_8).contains("619402"))

        // Cold app restart starts Finance locked when financeLockEnabled=true
        val session2 = newPersistedSession(wrappingKey) { now }
        assertTrue(session2.isFinanceLockEnabled.value)
        assertTrue(session2.isPinConfigured.value)
        assertFalse(session2.isFinanceUnlocked.value)

        // Wrong PIN fails, zeroizes buffer, and persists progressive backoff throttle across restarts
        val wrongBuffer = "000000".toCharArray()
        assertFalse(session2.unlockWithPin(wrongBuffer))
        assertTrue(wrongBuffer.all { it == '\u0000' })
        assertEquals(1, session2.failedAttempts.value)
        assertTrue(session2.isThrottled(now))

        val session3 = newPersistedSession(wrappingKey) { now }
        assertEquals(1, session3.failedAttempts.value)
        assertTrue(session3.isThrottled(now))
        assertFalse(session3.unlockWithPin("619402".toCharArray()))

        // Advance past 2s backoff -> correct PIN unlocks and resets throttle
        now += 3_000L
        assertTrue(session3.unlockWithPin("619402".toCharArray()))
        assertTrue(session3.isFinanceUnlocked.value)
        assertEquals(0, session3.failedAttempts.value)
        assertFalse(session3.isThrottled(now))
    }

    @Test
    fun `finance session enforces inactivity timeout and rejects tampered encrypted state`() {
        val wrappingKey = testWrappingKey()
        var now = 30_000_000L
        val session = newPersistedSession(wrappingKey) { now }
        session.configureFinancePin("619402".toCharArray())
        session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)

        // Lock on background / tab leave keeps preference enabled
        session.lockSession()
        assertFalse(session.isFinanceUnlocked.value)
        assertTrue(session.isFinanceLockEnabled.value)

        // Re-unlock via biometrics and verify 5-minute inactivity timeout
        assertEquals(null, session.nextAutoLockDelayMillis())
        session.unlockWithBiometricSuccess()
        assertTrue(session.isFinanceUnlocked.value)
        assertEquals(5L * 60L * 1000L, session.nextAutoLockDelayMillis())
        now += 60_000L
        assertEquals(4L * 60L * 1000L, session.nextAutoLockDelayMillis())
        now += 4L * 60L * 1000L + 1L
        assertEquals(0L, session.nextAutoLockDelayMillis())
        session.checkAutoLockOnTimeout()
        assertFalse(session.isFinanceUnlocked.value)
        assertEquals(null, session.nextAutoLockDelayMillis())

        // Tampering with encrypted state file fails AEAD verification
        val stateFile = File(tempDir, KeystoreFinancePinStore.ENCRYPTED_STATE_FILE_NAME)
        val tampered =
            stateFile.readBytes().also { bytes ->
                bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0xFF).toByte()
            }
        stateFile.writeBytes(tampered)
        assertThrows(GeneralSecurityException::class.java) {
            KeystoreFinancePinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }).read()
        }
    }

    @Test
    fun `finance auth session is strictly independent from private vault auth session`() {
        val vaultKey = testWrappingKey()
        val financeKey = testWrappingKey()
        val vaultSession =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { vaultKey }),
                pbkdf2Iterations = 10_000,
            )
        val financeSession =
            FinanceAuthSessionManager(
                pinStore = KeystoreFinancePinStore(noBackupDir = tempDir, wrappingKeyProvider = { financeKey }),
                pbkdf2Iterations = 10_000,
            )

        vaultSession.unlockVaultWithBiometricSuccess()
        vaultSession.configureVaultPin("1111".toCharArray())
        vaultSession.lockSession()
        financeSession.configureFinancePin("2222".toCharArray())
        financeSession.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)

        // Unlocking Private Vault must NEVER unlock Finance Passbook
        assertTrue(vaultSession.unlockVaultWithPin("1111".toCharArray()))
        assertTrue(vaultSession.isUnlocked.value)
        assertFalse(financeSession.isFinanceUnlocked.value)

        vaultSession.unlockVaultWithBiometricSuccess()
        assertTrue(vaultSession.isUnlocked.value)
        assertFalse(financeSession.isFinanceUnlocked.value)

        // Vault PIN must not unlock Finance, and locking Vault leaves Finance independent
        vaultSession.lockSession()
        assertFalse(vaultSession.isUnlocked.value)
        assertFalse(financeSession.unlockWithPin("1111".toCharArray()))

        // Unlocking Finance via biometrics must NEVER unlock Private Vault
        financeSession.unlockWithBiometricSuccess()
        assertTrue(financeSession.isFinanceUnlocked.value)
        assertFalse(vaultSession.isUnlocked.value)

        // Unlocking Finance via Finance PIN must NEVER unlock Private Vault
        financeSession.lockSession()
        assertTrue(financeSession.unlockWithPin("2222".toCharArray()))
        assertTrue(financeSession.isFinanceUnlocked.value)
        assertFalse(vaultSession.isUnlocked.value)
    }

    @Test
    fun `configureFinancePin blocks unauthenticated overwrite when finance lock is enabled and locked`() {
        val financeSession = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
        financeSession.configureFinancePin("2468".toCharArray())
        financeSession.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)

        val overwriteAttempt = "9999".toCharArray()
        assertThrows(IllegalStateException::class.java) {
            financeSession.configureFinancePin(overwriteAttempt)
        }
        assertTrue(overwriteAttempt.all { it == '\u0000' })

        // Device-lock recovery unlocks session and allows setting a new Finance PIN
        financeSession.unlockWithBiometricSuccess()
        financeSession.configureFinancePin("9999".toCharArray())
        financeSession.lockSession()
        assertTrue(financeSession.unlockWithPin("9999".toCharArray()))
    }

    @Test
    fun `finance pinStore read exception fails closed and requires biometric recovery`() {
        var shouldThrowOnRead = true
        val delegate = InMemoryFinancePinStore()
        val failingStore =
            object : FinancePinStore {
                override val policy: FinancePinKeyPolicy = delegate.policy

                override fun read(): FinancePinRecord {
                    if (shouldThrowOnRead) {
                        throw GeneralSecurityException("Simulated Keystore AEAD failure")
                    }
                    return delegate.read()
                }

                override fun write(record: FinancePinRecord) = delegate.write(record)

                override fun clear() = delegate.clear()
            }

        val session =
            FinanceAuthSessionManager(
                pinStore = failingStore,
                pbkdf2Iterations = 10_000,
            )
        assertTrue(session.hasPinStorageReadError.value)
        assertTrue(session.isFinanceLockEnabled.value)
        assertTrue(session.isPinConfigured.value)
        assertFalse(session.isFinanceUnlocked.value)

        // PIN unlock and unauthenticated PIN reconfiguration must both fail closed
        assertFalse(session.unlockWithPin("1234".toCharArray()))
        assertFalse(session.isFinanceUnlocked.value)
        val blockedPin = "1234".toCharArray()
        assertThrows(IllegalStateException::class.java) {
            session.configureFinancePin(blockedPin)
        }
        assertTrue(blockedPin.all { it == '\u0000' })
        assertTrue(session.hasPinStorageReadError.value)

        // Biometric / device-credential recovery unlocks session and allows configuring a fresh Finance PIN
        shouldThrowOnRead = false
        session.unlockWithBiometricSuccess()
        assertTrue(session.isFinanceUnlocked.value)
        session.configureFinancePin("5678".toCharArray())
        assertFalse(session.hasPinStorageReadError.value)
        assertTrue(session.isPinConfigured.value)
        assertTrue(session.isFinanceLockEnabled.value)
        session.lockSession()
        assertTrue(session.unlockWithPin("5678".toCharArray()))
    }

    @Test
    fun `corrupted base64 in FinancePinRecord fails closed with storage read error`() {
        val corruptedStore =
            InMemoryFinancePinStore().apply {
                write(
                    FinancePinRecord(
                        financeLockEnabled = false,
                        saltBase64 = "!!!not-valid-base64!!!",
                        pinHashBase64 = "also-invalid@@@",
                    ),
                )
            }

        val session =
            FinanceAuthSessionManager(
                pinStore = corruptedStore,
                pbkdf2Iterations = 10_000,
            )
        assertTrue(session.hasPinStorageReadError.value)
        assertTrue(session.isFinanceLockEnabled.value)
        assertTrue(session.isPinConfigured.value)
        assertFalse(session.isFinanceUnlocked.value)
        assertFalse(session.unlockWithPin("1234".toCharArray()))
    }

    @Test
    fun `async ioDispatcher offloads FinancePinStore IO from caller thread and coalesces writes`() =
        runBlocking {
            val callerThreadName = Thread.currentThread().name
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val firstWriteStarted = CountDownLatch(1)
            val allowFirstWrite = CountDownLatch(1)
            val initialRecord =
                FinancePinRecord(
                    financeLockEnabled = true,
                    saltBase64 = "AQIDBAUGBwgJCgsMDQ4PEA==",
                    pinHashBase64 = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
                    pbkdf2Iterations = 10_000,
                    failedAttempts = 2,
                    throttledUntilMillis = 999_999L,
                )
            val store =
                ThreadRecordingDelayedFinancePinStore(
                    initialRecord = initialRecord,
                    delayMillis = 0L,
                    readStartedLatch = readStarted,
                    allowReadLatch = allowRead,
                    firstWriteStartedLatch = firstWriteStarted,
                    allowFirstWriteLatch = allowFirstWrite,
                )
            val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "finance-io-test") }
            try {
                val session =
                    FinanceAuthSessionManager(
                        pinStore = store,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertFalse(session.isAuthStateHydrated.value)
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                allowRead.countDown()

                session.awaitHydration()
                assertTrue(session.isAuthStateHydrated.value)
                assertTrue(session.isFinanceLockEnabled.value)

                // Trigger write #1 and hold it in flight while queuing 3 rapid mutations
                session.unlockWithBiometricSuccess()
                assertTrue(firstWriteStarted.await(5, TimeUnit.SECONDS))
                session.setFinanceLockEnabled(false)
                session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
                session.setFinanceLockEnabled(false)
                allowFirstWrite.countDown()

                session.flushPendingPersistence()
                assertTrue(store.readThreads.isNotEmpty())
                assertTrue(store.readThreads.none { it == callerThreadName })
                assertTrue(store.writeThreads.isNotEmpty())
                assertTrue(store.writeThreads.none { it == callerThreadName })
                assertEquals(2, store.writeCount)
                assertFalse(store.latestRecord().financeLockEnabled)
                assertEquals(0, store.latestRecord().failedAttempts)
            } finally {
                allowRead.countDown()
                allowFirstWrite.countDown()
                executor.shutdownNow()
            }
        }

    @Test
    fun `async KeystoreFinancePinStore persistence survives restarts after flushPendingPersistence`() =
        runBlocking {
            val wrappingKey = testWrappingKey()
            val now = 50_000_000L
            val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "finance-restart-io") }
            try {
                val dispatcher = executor.asCoroutineDispatcher()
                val session1 =
                    FinanceAuthSessionManager(
                        pinStore = KeystoreFinancePinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                        clockMillis = { now },
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = dispatcher,
                    )
                session1.awaitHydration()
                session1.configureFinancePin("4242".toCharArray())
                session1.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                session1.flushPendingPersistence()

                val session2 =
                    FinanceAuthSessionManager(
                        pinStore = KeystoreFinancePinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                        clockMillis = { now },
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = dispatcher,
                    )
                session2.awaitHydration()
                assertTrue(session2.isFinanceLockEnabled.value)
                assertTrue(session2.isPinConfigured.value)
                assertFalse(session2.isFinanceUnlocked.value)
            } finally {
                executor.shutdownNow()
            }
        }

    @Test
    fun `configureFinancePin persists before mutating memory and rolls back on write failure`() {
        val delegate = InMemoryFinancePinStore()
        var failWrites = false
        val flakeyStore =
            object : FinancePinStore {
                override val policy: FinancePinKeyPolicy = delegate.policy

                override fun read(): FinancePinRecord = delegate.read()

                override fun write(record: FinancePinRecord) {
                    if (failWrites) {
                        throw IOException("Simulated disk write failure")
                    }
                    delegate.write(record)
                }

                override fun clear() = delegate.clear()
            }

        val session =
            FinanceAuthSessionManager(
                pinStore = flakeyStore,
                pbkdf2Iterations = 10_000,
            )
        session.configureFinancePin("1234".toCharArray())
        session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        val recordBeforeFailure = delegate.read()

        // Failing PIN update must throw, zeroize input PIN, and preserve previous PIN in memory
        failWrites = true
        val newPinAttempt = "9876".toCharArray()
        assertThrows(IOException::class.java) {
            session.configureFinancePin(newPinAttempt)
        }
        assertTrue(newPinAttempt.all { it == '\u0000' })
        assertEquals(recordBeforeFailure, delegate.read())

        failWrites = false
        session.lockSession()
        assertFalse(session.unlockWithPin("9876".toCharArray()))
        session.unlockWithBiometricSuccess()
        session.lockSession()
        assertTrue(session.unlockWithPin("1234".toCharArray()))
    }

    @Test
    fun `configureFinancePin keeps read error active when recovery write fails`() {
        val failingStore =
            object : FinancePinStore {
                override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                override fun read(): FinancePinRecord = throw GeneralSecurityException("Corrupted keystore state")

                override fun write(record: FinancePinRecord): Unit = throw IOException("Storage still unavailable")

                override fun clear() = Unit
            }

        val session =
            FinanceAuthSessionManager(
                pinStore = failingStore,
                pbkdf2Iterations = 10_000,
            )
        assertTrue(session.hasPinStorageReadError.value)
        session.unlockWithBiometricSuccess()

        val recoveryPin = "5678".toCharArray()
        assertThrows(IOException::class.java) {
            session.configureFinancePin(recoveryPin)
        }
        assertTrue(recoveryPin.all { it == '\u0000' })
        assertTrue(session.hasPinStorageReadError.value)
        assertTrue(session.isPinConfigured.value)
        assertTrue(session.isFinanceLockEnabled.value)
        session.lockSession()
        assertFalse(session.unlockWithPin("5678".toCharArray()))
    }

    @Test
    fun `setFinanceLockEnabled blocks disabling or unlocking while Finance Lock is enabled and locked`() {
        val session = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
        session.configureFinancePin("123456".toCharArray())
        session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        assertTrue(session.isFinanceLockEnabled.value)
        assertFalse(session.isFinanceUnlocked.value)

        // Case 1: disabling while locked must fail closed
        assertThrows(IllegalStateException::class.java) {
            session.setFinanceLockEnabled(enabled = false, unlockCurrentSession = false)
        }
        assertTrue(session.isFinanceLockEnabled.value)
        assertFalse(session.isFinanceUnlocked.value)

        // Case 2: unlocking via unlockCurrentSession = true while locked must fail closed
        assertThrows(IllegalStateException::class.java) {
            session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        }
        assertTrue(session.isFinanceLockEnabled.value)
        assertFalse(session.isFinanceUnlocked.value)

        // Re-arming / tightening lock while locked remains allowed
        session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        assertTrue(session.isFinanceLockEnabled.value)
        assertFalse(session.isFinanceUnlocked.value)

        // Authenticated unlock allows disabling Finance Lock
        assertTrue(session.unlockWithPin("123456".toCharArray()))
        session.setFinanceLockEnabled(enabled = false)
        assertFalse(session.isFinanceLockEnabled.value)
        assertTrue(session.isFinanceUnlocked.value)
    }

    @Test
    fun `setFinanceLockEnabled fails closed during pin storage read error`() {
        val failingStore =
            object : FinancePinStore {
                override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                override fun read(): FinancePinRecord = throw GeneralSecurityException("Simulated Keystore read failure")

                override fun write(record: FinancePinRecord) = Unit

                override fun clear() = Unit
            }

        val failingSession =
            FinanceAuthSessionManager(
                pinStore = failingStore,
                pbkdf2Iterations = 10_000,
            )
        assertTrue(failingSession.hasPinStorageReadError.value)
        assertTrue(failingSession.isFinanceLockEnabled.value)
        assertFalse(failingSession.isFinanceUnlocked.value)

        // Case 3: unlocking or disabling during storage read error must fail closed
        assertThrows(IllegalStateException::class.java) {
            failingSession.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        }
        assertFalse(failingSession.isFinanceUnlocked.value)
        assertTrue(failingSession.isFinanceLockEnabled.value)

        assertThrows(IllegalStateException::class.java) {
            failingSession.setFinanceLockEnabled(enabled = false, unlockCurrentSession = false)
        }
        assertFalse(failingSession.isFinanceUnlocked.value)
        assertTrue(failingSession.isFinanceLockEnabled.value)
    }

    @Test
    fun `verifyPinWithoutChangingSessionLock preserves session lock state and enforces throttling`() {
        var now = 40_000_000L
        val session =
            FinanceAuthSessionManager(
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        session.configureFinancePin("654321".toCharArray())
        session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        assertFalse(session.isFinanceUnlocked.value)

        // Valid PIN verifies without unlocking a locked session
        val lockedValidPin = "654321".toCharArray()
        assertTrue(session.verifyPinWithoutChangingSessionLock(lockedValidPin))
        assertTrue(lockedValidPin.all { it == '\u0000' })
        assertFalse(session.isFinanceUnlocked.value)
        assertEquals(0, session.failedAttempts.value)

        // Wrong PIN while unlocked preserves unlocked session while recording failedAttempts and throttle
        assertTrue(session.unlockWithPin("654321".toCharArray()))
        assertTrue(session.isFinanceUnlocked.value)

        val wrongPin = "000000".toCharArray()
        assertFalse(session.verifyPinWithoutChangingSessionLock(wrongPin))
        assertTrue(wrongPin.all { it == '\u0000' })
        assertTrue(session.isFinanceUnlocked.value)
        assertTrue(session.isFinanceLockEnabled.value)
        assertEquals(1, session.failedAttempts.value)
        assertTrue(session.isThrottled(now))

        // After throttle expires, valid PIN resets attempts and keeps session unlocked
        now += 5_000L
        assertTrue(session.verifyPinWithoutChangingSessionLock("654321".toCharArray()))
        assertTrue(session.isFinanceUnlocked.value)
        assertEquals(0, session.failedAttempts.value)
        assertFalse(session.isThrottled(now))
    }

    @Test
    fun `expired Finance inactivity and external picker grace deadlines block lock and PIN mutators`() {
        var now = 50_000_000L
        val session = FinanceAuthSessionManager(clockMillis = { now }, inactivityTimeoutMillis = 60_000L, pbkdf2Iterations = 10_000)
        session.configureFinancePin("123456".toCharArray())
        session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        assertTrue(session.isFinanceUnlocked.value)

        // Expire inactivity without calling checkAutoLockOnTimeout()
        now += 60_000L
        assertThrows(IllegalStateException::class.java) { session.setFinanceLockEnabled(enabled = false) }
        assertFalse(session.isFinanceUnlocked.value)
        assertTrue(session.isFinanceLockEnabled.value)

        // Re-unlock, arm external picker grace, background, and let grace expire
        assertTrue(session.unlockWithPin("123456".toCharArray()))
        assertTrue(session.armExternalPickerGraceWindow(graceMillis = 10_000L))
        assertFalse(session.lockSessionOnBackground())
        now += 10_000L
        assertThrows(IllegalStateException::class.java) {
            session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        }
        assertFalse(session.isFinanceUnlocked.value)
        assertThrows(IllegalStateException::class.java) { session.configureFinancePin("654321".toCharArray()) }
        assertTrue(session.verifyPinWithoutChangingSessionLock("123456".toCharArray()))
    }

    @Test
    fun `pre-hydration setFinanceLockEnabled with unlockCurrentSession false keeps session locked after hydration`() {
        val readStarted = CountDownLatch(1)
        val allowRead = CountDownLatch(1)
        val store =
            ThreadRecordingDelayedFinancePinStore(
                delayMillis = 0L,
                readStartedLatch = readStarted,
                allowReadLatch = allowRead,
            )
        val executor = Executors.newSingleThreadExecutor()
        try {
            val session =
                FinanceAuthSessionManager(
                    pinStore = store,
                    pbkdf2Iterations = 10_000,
                    ioDispatcher = executor.asCoroutineDispatcher(),
                )
            assertTrue(readStarted.await(5, TimeUnit.SECONDS))
            assertFalse(session.isAuthStateHydrated.value)
            session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            assertTrue(session.isFinanceLockEnabled.value)
            assertFalse(session.isFinanceUnlocked.value)
            allowRead.countDown()
            runBlocking { session.awaitHydration() }
            assertTrue(session.isFinanceLockEnabled.value)
            assertFalse(session.isFinanceUnlocked.value)
        } finally {
            allowRead.countDown()
            executor.shutdownNow()
        }
    }
}

private class ThreadRecordingDelayedFinancePinStore(
    initialRecord: FinancePinRecord = FinancePinRecord(),
    private val delayMillis: Long = 50L,
    private val readStartedLatch: CountDownLatch? = null,
    private val allowReadLatch: CountDownLatch? = null,
    private val firstWriteStartedLatch: CountDownLatch? = null,
    private val allowFirstWriteLatch: CountDownLatch? = null,
) : FinancePinStore {
    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()
    private val delegate = InMemoryFinancePinStore().apply { write(initialRecord) }
    val readThreads = CopyOnWriteArrayList<String>()
    val writeThreads = CopyOnWriteArrayList<String>()

    @Volatile
    var writeCount: Int = 0
        private set

    fun latestRecord(): FinancePinRecord = delegate.read()

    override fun read(): FinancePinRecord {
        readThreads.add(Thread.currentThread().name)
        readStartedLatch?.countDown()
        allowReadLatch?.await(5, TimeUnit.SECONDS)
        if (delayMillis > 0L) Thread.sleep(delayMillis)
        return delegate.read()
    }

    override fun write(record: FinancePinRecord) {
        writeThreads.add(Thread.currentThread().name)
        if (writeCount == 0) {
            firstWriteStartedLatch?.countDown()
            allowFirstWriteLatch?.await(5, TimeUnit.SECONDS)
        }
        if (delayMillis > 0L) Thread.sleep(delayMillis)
        writeCount += 1
        delegate.write(record)
    }

    override fun clear() {
        delegate.clear()
    }
}
