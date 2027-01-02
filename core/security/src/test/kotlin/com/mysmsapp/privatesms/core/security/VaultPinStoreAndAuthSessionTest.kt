package com.mysmsapp.privatesms.core.security

import android.os.Build
import androidx.biometric.BiometricManager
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

class VaultPinStoreAndAuthSessionTest {
    @TempDir
    lateinit var tempDir: File

    private fun testWrappingKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `vault pin wrapping key policy enforces non-biometric AES-256-GCM invariant`() {
        val policy = VaultPinKeyPolicy()
        assertFalse(policy.userAuthenticationRequired)
        assertEquals(256, policy.keySizeBits)
        assertEquals(128, policy.gcmTagLengthBits)
        assertTrue(policy.preferStrongBoxWhenAvailable)

        assertThrows(IllegalArgumentException::class.java) {
            VaultPinKeyPolicy(userAuthenticationRequired = true)
        }
    }

    @Test
    fun `persisted vault PIN survives restarts without plaintext on disk and rejects tampering`() {
        val wrappingKey = testWrappingKey()
        var now = 10_000_000L

        val store1 =
            KeystoreVaultPinStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { wrappingKey },
            )
        val session1 =
            VaultAuthSessionManager(
                pinStore = store1,
                clockMillis = { now },
                inactivityTimeoutMillis = 5L * 60L * 1000L,
                pbkdf2Iterations = 20_000,
            )
        assertFalse(session1.isPinConfigured.value)

        session1.unlockVaultWithBiometricSuccess()
        val pinBuffer = "482915".toCharArray()
        session1.configureVaultPin(pinBuffer)
        assertTrue(session1.isPinConfigured.value)
        // Verify input PIN buffer was zeroized immediately in finally block
        assertTrue(pinBuffer.all { it == '\u0000' })

        val keysetFile = File(tempDir, KeystoreVaultPinStore.WRAPPED_KEYSET_FILE_NAME)
        val stateFile = File(tempDir, KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME)
        assertTrue(keysetFile.exists())
        assertTrue(stateFile.exists())
        val rawDiskText = String(stateFile.readBytes(), StandardCharsets.UTF_8)
        assertFalse(rawDiskText.contains("482915"))

        // Simulate app restart with brand-new store & session manager instances
        val store2 =
            KeystoreVaultPinStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { wrappingKey },
            )
        val session2 =
            VaultAuthSessionManager(
                pinStore = store2,
                clockMillis = { now },
                inactivityTimeoutMillis = 5L * 60L * 1000L,
                pbkdf2Iterations = 20_000,
            )
        assertTrue(session2.isPinConfigured.value)
        assertFalse(session2.isUnlocked.value)

        // Wrong PIN fails and persists exponential throttle across restarts
        val wrongBuffer = "111111".toCharArray()
        assertFalse(session2.unlockVaultWithPin(wrongBuffer))
        assertTrue(wrongBuffer.all { it == '\u0000' })
        assertEquals(1, session2.failedAttempts.value)
        assertTrue(session2.isThrottled(now))

        // Restart during throttle window: throttle state must still be enforced
        val session3 =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                clockMillis = { now },
                inactivityTimeoutMillis = 5L * 60L * 1000L,
                pbkdf2Iterations = 20_000,
            )
        assertEquals(1, session3.failedAttempts.value)
        assertTrue(session3.isThrottled(now))
        assertFalse(session3.unlockVaultWithPin("482915".toCharArray()))

        // Advance past 2s backoff -> correct PIN unlocks and resets throttle
        now += 3_000L
        assertTrue(session3.unlockVaultWithPin("482915".toCharArray()))
        assertTrue(session3.isUnlocked.value)
        assertEquals(0, session3.failedAttempts.value)
        assertFalse(session3.isThrottled(now))

        // Advance past 5-minute inactivity timeout -> auto-lock engages
        now += 5L * 60L * 1000L + 1L
        session3.checkAutoLockOnTimeout()
        assertFalse(session3.isUnlocked.value)

        // Tampering with ciphertext fails AEAD decryption
        val tampered =
            stateFile.readBytes().also { bytes ->
                bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0xFF).toByte()
            }
        stateFile.writeBytes(tampered)
        assertThrows(GeneralSecurityException::class.java) {
            KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }).read()
        }
    }

    @Test
    fun `configureVaultPin enforces 4 to 8 digit range and numeric characters`() {
        val session = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        session.unlockVaultWithBiometricSuccess()
        assertThrows(IllegalArgumentException::class.java) {
            session.configureVaultPin("123".toCharArray())
        }
        assertThrows(IllegalArgumentException::class.java) {
            session.configureVaultPin("123456789".toCharArray())
        }
        assertThrows(IllegalArgumentException::class.java) {
            session.configureVaultPin("12ab".toCharArray())
        }
        session.configureVaultPin("12345678".toCharArray())
        session.lockSession()
        assertTrue(session.unlockVaultWithPin("12345678".toCharArray()))
    }

    @Test
    fun `configureVaultPin allows clean initial bootstrap and unlocks Vault and App Lock`() {
        val bootstrapSession =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 10_000,
            )
        assertTrue(bootstrapSession.canBootstrapInitialPin(hasExistingProtectedVaultItems = false))
        assertFalse(bootstrapSession.canBootstrapInitialPin(hasExistingProtectedVaultItems = true))
        val initialPin = "1234".toCharArray()
        bootstrapSession.configureVaultPin(initialPin, hasExistingProtectedVaultItems = false)
        assertTrue(initialPin.all { it == '\u0000' })
        assertTrue(bootstrapSession.isPinConfigured.value)
        assertTrue(bootstrapSession.isUnlocked.value)
        assertTrue(bootstrapSession.isAppUnlocked.value)
        assertFalse(bootstrapSession.canBootstrapInitialPin(hasExistingProtectedVaultItems = false))
        bootstrapSession.lockSession()
        assertFalse(bootstrapSession.isUnlocked.value)
        assertTrue(bootstrapSession.unlockVaultWithPin("1234".toCharArray()))
    }

    @Test
    fun `configureVaultPin rejects locked calls when protected state exists`() {
        // Bypass path 1: fresh locked session with existing vaulted items must reject unauthenticated PIN setup
        val sessionA =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 10_000,
            )
        val blockedFirstPin = "1234".toCharArray()
        assertThrows(IllegalStateException::class.java) {
            sessionA.configureVaultPin(blockedFirstPin, hasExistingProtectedVaultItems = true)
        }
        assertTrue(blockedFirstPin.all { it == '\u0000' })
        assertFalse(sessionA.isPinConfigured.value)
        assertFalse(sessionA.isUnlocked.value)
        assertFalse(sessionA.isAppUnlocked.value)
        assertFalse(sessionA.unlockVaultWithPin("1234".toCharArray()))
        assertFalse(sessionA.isUnlocked.value)

        // Bypass path 2: overwriting an existing PIN while locked must fail and preserve salt, hash, and throttle counters
        var now = 1_000_000L
        val storeB = InMemoryVaultPinStore()
        val sessionB =
            VaultAuthSessionManager(
                pinStore = storeB,
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        sessionB.unlockVaultWithBiometricSuccess()
        sessionB.configureVaultPin("9876".toCharArray())
        assertTrue(sessionB.isPinConfigured.value)
        sessionB.lockSession()

        // Record a failed attempt so throttle counters are non-zero
        assertFalse(sessionB.unlockVaultWithPin("0000".toCharArray()))
        assertEquals(1, sessionB.failedAttempts.value)
        val recordBeforeLockedOverwrite = storeB.read()

        val overwriteAttempt = "1234".toCharArray()
        assertThrows(IllegalStateException::class.java) {
            sessionB.configureVaultPin(overwriteAttempt)
        }
        assertTrue(overwriteAttempt.all { it == '\u0000' })
        assertEquals(recordBeforeLockedOverwrite, storeB.read())
        assertEquals(1, sessionB.failedAttempts.value)
        assertTrue(sessionB.isThrottled(now))

        // After backoff expires, original PIN still unlocks and new PIN works once unlocked
        now += 3_000L
        assertFalse(sessionB.unlockVaultWithPin("1234".toCharArray()))
        now += 5_000L
        assertTrue(sessionB.unlockVaultWithPin("9876".toCharArray()))
        assertTrue(sessionB.isUnlocked.value)
        sessionB.configureVaultPin("8642".toCharArray())
        sessionB.lockSession()
        assertTrue(sessionB.unlockVaultWithPin("8642".toCharArray()))
    }

    @Suppress("TooGenericExceptionThrown")
    @Test
    fun `pinStore read failure fails closed and blocks unauthenticated PIN reconfiguration`() {
        var shouldThrowOnRead = true
        val delegate = InMemoryVaultPinStore()
        val failingStore =
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = delegate.policy

                override fun read(): VaultPinRecord {
                    if (shouldThrowOnRead) {
                        throw IOException("Simulated Keystore or I/O read failure")
                    }
                    return delegate.read()
                }

                override fun write(record: VaultPinRecord) = delegate.write(record)

                override fun clear() = delegate.clear()
            }

        // Bypass path 3: storage read error must NOT reset isPinConfigured to false or allow unauthenticated setup
        val session =
            VaultAuthSessionManager(
                pinStore = failingStore,
                pbkdf2Iterations = 10_000,
            )
        assertTrue(session.hasPinStorageReadError.value)
        assertTrue(session.isPinConfigured.value)
        assertFalse(session.isUnlocked.value)

        val attemptPin = "1234".toCharArray()
        assertThrows(IllegalStateException::class.java) {
            session.configureVaultPin(attemptPin)
        }
        assertTrue(attemptPin.all { it == '\u0000' })
        assertFalse(session.unlockVaultWithPin("1234".toCharArray()))
        assertFalse(session.isUnlocked.value)
        assertTrue(session.hasPinStorageReadError.value)

        // Biometric / device-credential recovery unlocks session and allows configuring a new PIN
        shouldThrowOnRead = false
        session.unlockVaultWithBiometricSuccess()
        assertTrue(session.isUnlocked.value)
        session.configureVaultPin("5678".toCharArray())
        assertFalse(session.hasPinStorageReadError.value)
        assertTrue(session.isPinConfigured.value)
        session.lockSession()
        assertTrue(session.unlockVaultWithPin("5678".toCharArray()))
    }

    @Test
    fun `biometric authenticator resolves API-safe authenticator bitmasks`() {
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            AndroidXVaultBiometricAuthenticator.resolveAllowedAuthenticators(
                allowDeviceCredentialFallback = true,
                sdkInt = Build.VERSION_CODES.R,
            ),
        )
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            AndroidXVaultBiometricAuthenticator.resolveAllowedAuthenticators(
                allowDeviceCredentialFallback = true,
                sdkInt = Build.VERSION_CODES.Q,
            ),
        )
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_STRONG,
            AndroidXVaultBiometricAuthenticator.resolveAllowedAuthenticators(
                allowDeviceCredentialFallback = false,
                sdkInt = Build.VERSION_CODES.R,
            ),
        )
    }

    @Test
    fun `appLockEnabled persists across restarts and lockSession relocks Vault and App Lock`() {
        val wrappingKey = testWrappingKey()
        val now = 20_000_000L

        val store1 =
            KeystoreVaultPinStore(
                noBackupDir = tempDir,
                wrappingKeyProvider = { wrappingKey },
            )
        val session1 =
            VaultAuthSessionManager(
                pinStore = store1,
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        assertFalse(session1.isAppLockEnabled.value)

        session1.unlockVaultWithBiometricSuccess()
        session1.configureVaultPin("5678".toCharArray())
        session1.setAppLockEnabled(true)
        assertTrue(session1.isAppLockEnabled.value)

        // Simulate cold restart with brand-new store and session manager
        val session2 =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        assertTrue(session2.isAppLockEnabled.value)
        assertFalse(session2.isUnlocked.value)
        assertFalse(session2.isAppUnlocked.value)

        // Unlocking App Lock with PIN unlocks only App Lock, keeping Private Vault locked
        assertTrue(session2.unlockAppWithPin("5678".toCharArray()))
        assertTrue(session2.isAppUnlocked.value)
        assertFalse(session2.isUnlocked.value)

        // Unlocking Private Vault with PIN unlocks Private Vault explicitly
        assertTrue(session2.unlockVaultWithPin("5678".toCharArray()))
        assertTrue(session2.isUnlocked.value)
        assertTrue(session2.isAppUnlocked.value)

        // lockSession() (e.g. MainActivity.onStop()) locks both Vault and App Lock
        session2.lockSession()
        assertFalse(session2.isUnlocked.value)
        assertFalse(session2.isAppUnlocked.value)
        assertTrue(session2.isAppLockEnabled.value)

        // Disabling requires unlocked session and persists across restart
        assertTrue(session2.unlockAppWithPin("5678".toCharArray()))
        session2.setAppLockEnabled(false)
        val session3 =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        assertFalse(session3.isAppLockEnabled.value)
    }

    @Test
    fun `configureVaultPin blocks unauthenticated setup when app lock is enabled`() {
        val appLockedSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                setAppLockEnabled(true)
                lockSession()
            }
        val appPin = "8765".toCharArray()
        assertThrows(IllegalStateException::class.java) {
            appLockedSession.configureVaultPin(appPin)
        }
        assertFalse(appLockedSession.isPinConfigured.value)
        assertTrue(appPin.all { it == '\u0000' })

        appLockedSession.unlockVaultWithBiometricSuccess()
        appLockedSession.configureVaultPin("8765".toCharArray())
        assertTrue(appLockedSession.isPinConfigured.value)
    }

    @Test
    fun `lockVaultSession locks only vault without locking whole-app session`() {
        val session =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1122".toCharArray())
                setAppLockEnabled(true)
                unlockAppWithBiometricSuccess()
                unlockVaultWithBiometricSuccess()
            }
        assertTrue(session.isUnlocked.value)
        assertTrue(session.isAppUnlocked.value)

        session.lockVaultSession()
        assertFalse(session.isUnlocked.value)
        assertTrue(session.isAppUnlocked.value)
    }

    @Test
    fun `onUserInteraction and checkAutoLockOnTimeout expire app session even when vault is locked`() {
        var now = 100_000_000L
        val timeout = 60_000L
        val session =
            VaultAuthSessionManager(
                clockMillis = { now },
                inactivityTimeoutMillis = timeout,
                pbkdf2Iterations = 10_000,
            ).apply {
                setAppLockEnabled(true)
                unlockAppWithBiometricSuccess()
            }
        assertFalse(session.isUnlocked.value)
        assertTrue(session.isAppUnlocked.value)

        // Activity before timeout refreshes lastAppActivityMillis
        now += 30_000L
        session.onUserInteraction()
        assertTrue(session.isAppUnlocked.value)

        // Advancing 30s more (total 60s since initial unlock, 30s since interaction) stays unlocked
        now += 30_000L
        session.checkAutoLockOnTimeout()
        assertTrue(session.isAppUnlocked.value)

        // Advancing past timeout from last interaction auto-locks App
        now += 30_000L
        session.checkAutoLockOnTimeout()
        assertFalse(session.isUnlocked.value)
        assertFalse(session.isAppUnlocked.value)

        // Also verify onUserInteraction auto-locks when called after timeout
        session.unlockAppWithBiometricSuccess()
        now += timeout + 1L
        session.onUserInteraction()
        assertFalse(session.isUnlocked.value)
        assertFalse(session.isAppUnlocked.value)
    }

    @Test
    fun `unlockAppWithPin and unlockAppWithBiometricSuccess leave Private Vault locked and block configureVaultPin`() {
        val manager = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        manager.unlockVaultWithBiometricSuccess()
        manager.configureVaultPin("1234".toCharArray())
        manager.setAppLockEnabled(true)

        manager.lockSession()
        val pinBuffer = "1234".toCharArray()
        val pinMatched = manager.unlockAppWithPin(pinBuffer)
        assertTrue(pinBuffer.all { it == '\u0000' })
        assertTrue(pinMatched)
        assertTrue(manager.isAppUnlocked.value)
        assertFalse(manager.isUnlocked.value)

        val reconfigureAttempt = "5678".toCharArray()
        assertThrows(IllegalStateException::class.java) {
            manager.configureVaultPin(reconfigureAttempt)
        }
        assertTrue(reconfigureAttempt.all { it == '\u0000' })
        assertFalse(manager.isUnlocked.value)

        manager.lockSession()
        manager.unlockAppWithBiometricSuccess()
        assertTrue(manager.isAppUnlocked.value)
        assertFalse(manager.isUnlocked.value)
        assertThrows(IllegalStateException::class.java) {
            manager.configureVaultPin("5678".toCharArray())
        }
    }

    @Test
    fun `unlockVaultWithPin and unlockVaultWithBiometricSuccess leave Whole-App Lock locked`() {
        val manager = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        manager.unlockVaultWithBiometricSuccess()
        manager.configureVaultPin("2468".toCharArray())
        manager.setAppLockEnabled(true)

        manager.lockSession()
        assertTrue(manager.unlockVaultWithPin("2468".toCharArray()))
        assertTrue(manager.isUnlocked.value)
        assertFalse(manager.isAppUnlocked.value)

        manager.lockSession()
        manager.unlockVaultWithBiometricSuccess()
        assertTrue(manager.isUnlocked.value)
        assertFalse(manager.isAppUnlocked.value)
    }

    @Test
    fun `verifyPinForAction and recordBiometricVerificationForAction keep Vault and App Lock locked`() {
        var now = 200_000_000L
        val manager =
            VaultAuthSessionManager(
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        manager.unlockVaultWithBiometricSuccess()
        manager.configureVaultPin("1357".toCharArray())
        manager.setAppLockEnabled(true)
        manager.lockSession()

        val wrongPin = "0000".toCharArray()
        assertFalse(manager.verifyPinForAction(wrongPin))
        assertTrue(wrongPin.all { it == '\u0000' })
        assertEquals(1, manager.failedAttempts.value)
        assertTrue(manager.isThrottled(now))
        assertFalse(manager.isUnlocked.value)
        assertFalse(manager.isAppUnlocked.value)

        // Throttled attempt rejects even the correct PIN
        assertFalse(manager.verifyPinForAction("1357".toCharArray()))

        // After throttle expires, verifyPinForAction returns true without unlocking Vault or App
        now += 3_000L
        val validPin = "1357".toCharArray()
        assertTrue(manager.verifyPinForAction(validPin))
        assertTrue(validPin.all { it == '\u0000' })
        assertEquals(0, manager.failedAttempts.value)
        assertFalse(manager.isUnlocked.value)
        assertFalse(manager.isAppUnlocked.value)

        // Biometric action verification clears throttle without unlocking Vault or App
        assertFalse(manager.verifyPinForAction("9999".toCharArray()))
        assertEquals(1, manager.failedAttempts.value)
        manager.recordBiometricVerificationForAction()
        assertEquals(0, manager.failedAttempts.value)
        assertFalse(manager.isThrottled(now))
        assertFalse(manager.isUnlocked.value)
        assertFalse(manager.isAppUnlocked.value)

        // One-shot biometric PIN-change authorization permits configureVaultPin once without unlocking Private Vault
        manager.recordBiometricVerificationForAction(allowPinConfiguration = true)
        assertFalse(manager.isUnlocked.value)
        manager.configureVaultPin("8642".toCharArray())
        assertFalse(manager.isUnlocked.value)
        // Authorization is consumed after configureVaultPin; second call while locked must fail
        assertThrows(IllegalStateException::class.java) {
            manager.configureVaultPin("1357".toCharArray())
        }
        assertTrue(manager.verifyPinForAction("8642".toCharArray()))

        // Revoking authorization before configureVaultPin blocks PIN change
        manager.recordBiometricVerificationForAction(allowPinConfiguration = true)
        manager.revokePinConfigurationAuthorization()
        assertThrows(IllegalStateException::class.java) {
            manager.configureVaultPin("1357".toCharArray())
        }
    }

    @Test
    fun `separate inactivity timestamps auto-lock App Lock and Private Vault independently`() {
        var now = 300_000_000L
        val timeout = 60_000L
        val manager =
            VaultAuthSessionManager(
                clockMillis = { now },
                inactivityTimeoutMillis = timeout,
                pbkdf2Iterations = 10_000,
            )
        manager.setAppLockEnabled(true)

        // Unlock App at t=0
        manager.unlockAppWithBiometricSuccess()
        assertTrue(manager.isAppUnlocked.value)
        assertFalse(manager.isUnlocked.value)

        // Unlock Vault at t=30s
        now += 30_000L
        manager.unlockVaultWithBiometricSuccess()
        assertTrue(manager.isAppUnlocked.value)
        assertTrue(manager.isUnlocked.value)

        // At t=60s: App Lock has been idle for 60s (expires), Vault only 30s (remains unlocked)
        now += 30_000L
        manager.checkAutoLockOnTimeout()
        assertFalse(manager.isAppUnlocked.value)
        assertTrue(manager.isUnlocked.value)

        // At t=90s: Vault has been idle for 60s (expires)
        now += 30_000L
        manager.checkAutoLockOnTimeout()
        assertFalse(manager.isAppUnlocked.value)
        assertFalse(manager.isUnlocked.value)
    }

    @Test
    fun `domain-scoped interaction and timeout checks keep App Lock and Private Vault independent`() {
        var now = 300_000_000L
        val timeout = 5L * 60L * 1000L
        val session =
            VaultAuthSessionManager(
                clockMillis = { now },
                inactivityTimeoutMillis = timeout,
                pbkdf2Iterations = 10_000,
            ).apply {
                setAppLockEnabled(true)
                lockSession()
            }

        // Scenario 1: Unlock App Lock, use app outside Vault for 10 minutes -> App Lock stays unlocked, Vault stays locked
        session.unlockAppWithBiometricSuccess()
        assertTrue(session.isAppUnlocked.value)
        assertFalse(session.isUnlocked.value)

        repeat(5) {
            now += 2L * 60L * 1000L
            session.onAppUserInteraction()
            assertTrue(session.isAppUnlocked.value)
            assertFalse(session.isUnlocked.value)
        }
        // Opening Vault triggers Vault timeout check -> must NOT expire active App Lock
        session.checkVaultAutoLockOnTimeout()
        assertTrue(session.isAppUnlocked.value)
        assertFalse(session.isUnlocked.value)

        // Scenario 2: Both Vault and App Lock unlocked; App stays active while Vault goes idle past 5 min
        session.unlockVaultWithBiometricSuccess()
        assertTrue(session.isUnlocked.value)
        assertTrue(session.isAppUnlocked.value)

        now += 3L * 60L * 1000L
        session.onAppUserInteraction()
        now += 3L * 60L * 1000L
        // Vault is 6 min idle (expired), App Lock is 3 min idle (active)
        session.checkAutoLockOnTimeout()
        assertFalse(session.isUnlocked.value)
        assertTrue(session.isAppUnlocked.value)

        // Advance 2 more minutes -> App Lock now reaches 5 min idle and locks
        now += 2L * 60L * 1000L
        session.checkAppLockAutoLockOnTimeout()
        assertFalse(session.isAppUnlocked.value)
    }

    @Test
    fun `async ioDispatcher offloads VaultPinStore IO from caller thread and coalesces back-to-back writes`() =
        runBlocking {
            val callerThreadName = Thread.currentThread().name
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val firstWriteStarted = CountDownLatch(1)
            val allowFirstWrite = CountDownLatch(1)
            val store =
                ThreadRecordingDelayedVaultPinStore(
                    initialRecord =
                        VaultPinRecord(
                            saltBase64 = "AQIDBAUGBwgJCgsMDQ4PEA==",
                            pinHashBase64 = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=",
                            pbkdf2Iterations = 10_000,
                            failedAttempts = 2,
                            throttledUntilMillis = 999_999L,
                            appLockEnabled = true,
                        ),
                    delayMillis = 0L,
                    readStartedLatch = readStarted,
                    allowReadLatch = allowRead,
                    firstWriteStartedLatch = firstWriteStarted,
                    allowFirstWriteLatch = allowFirstWrite,
                )
            val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "vault-io-test") }
            try {
                val session =
                    VaultAuthSessionManager(
                        pinStore = store,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )
                assertFalse(session.isAuthStateHydrated.value)
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                allowRead.countDown()

                session.awaitHydration()
                assertTrue(session.isAuthStateHydrated.value)
                assertTrue(session.isAppLockEnabled.value)
                assertEquals(2, session.failedAttempts.value)

                // Trigger write #1 and hold it in flight while queuing 3 rapid mutations
                session.unlockAppWithBiometricSuccess()
                assertTrue(firstWriteStarted.await(5, TimeUnit.SECONDS))
                session.setAppLockEnabled(false)
                session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
                session.setAppLockEnabled(false)
                assertFalse(session.isAppLockEnabled.value)
                assertEquals(0, session.failedAttempts.value)
                allowFirstWrite.countDown()

                session.flushPendingPersistence()
                assertTrue(store.readThreads.isNotEmpty() && store.readThreads.none { it == callerThreadName })
                assertTrue(store.writeThreads.isNotEmpty() && store.writeThreads.none { it == callerThreadName })
                assertEquals(2, store.writeCount)
                assertFalse(store.latestRecord().appLockEnabled)
                assertEquals(0, store.latestRecord().failedAttempts)
            } finally {
                allowRead.countDown()
                allowFirstWrite.countDown()
                executor.shutdownNow()
            }
        }

    @Test
    fun `inactivityTimeoutMillis persists across restarts, validates presets, and updates dynamic lock timeout`() {
        val wrappingKey = testWrappingKey()
        var now = 20_000_000L

        val store1 = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey })
        val session1 =
            VaultAuthSessionManager(
                pinStore = store1,
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        assertEquals(VaultAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS, session1.inactivityTimeoutMillis.value)

        // Invalid preset rejected
        assertThrows(IllegalArgumentException::class.java) {
            session1.setInactivityTimeoutMillis(42_000L)
        }

        // Select 1-minute preset and verify persistence across restart
        session1.setInactivityTimeoutMillis(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS)
        assertEquals(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS, session1.inactivityTimeoutMillis.value)

        val store2 = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey })
        val session2 =
            VaultAuthSessionManager(
                pinStore = store2,
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            )
        assertEquals(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS, session2.inactivityTimeoutMillis.value)

        // Unlock both App Lock and Vault, advance 61s -> both auto-lock on 1-minute timeout
        session2.unlockVaultWithBiometricSuccess()
        session2.configureVaultPin("1357".toCharArray())
        session2.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        assertTrue(session2.isAppUnlocked.value)
        assertTrue(session2.isUnlocked.value)

        now += 30_000L
        session2.onAppUserInteraction()
        // Vault interaction NOT refreshed -> after another 31s, Vault times out (>60s) while App Lock stays unlocked (31s < 60s)
        now += 31_000L
        session2.checkAutoLockOnTimeout()
        assertFalse(session2.isUnlocked.value)
        assertTrue(session2.isAppUnlocked.value)

        // Advance another 30s (61s since last app interaction) -> App Lock auto-locks too
        now += 30_000L
        session2.checkAutoLockOnTimeout()
        assertFalse(session2.isAppUnlocked.value)
    }
}

class VaultPinBiometricUnlockPersistenceTest {
    @TempDir
    lateinit var tempDir: File

    private fun testWrappingKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `biometricUnlockEnabled defaults true, requires PIN to disable, persists across reloads, and resets on erasure`() {
        val wrappingKey = testWrappingKey()
        val store1 = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey })
        val session1 = VaultAuthSessionManager(pinStore = store1, pbkdf2Iterations = 10_000)

        assertTrue(session1.isBiometricUnlockEnabled.value)
        assertThrows(IllegalStateException::class.java) {
            session1.setBiometricUnlockEnabled(false)
        }
        assertTrue(session1.isBiometricUnlockEnabled.value)

        session1.unlockVaultWithBiometricSuccess()
        session1.configureVaultPin("4829".toCharArray())
        session1.setBiometricUnlockEnabled(false)
        assertFalse(session1.isBiometricUnlockEnabled.value)

        // Survives cold restart with a new store and session instance
        val session2 =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                pbkdf2Iterations = 10_000,
            )
        assertFalse(session2.isBiometricUnlockEnabled.value)

        // Re-enabling while locked fails closed; atomic PIN verification persists across restart
        assertThrows(IllegalStateException::class.java) {
            session2.setBiometricUnlockEnabled(true)
        }
        assertFalse(session2.isBiometricUnlockEnabled.value)
        assertTrue(session2.enableBiometricUnlockWithPin("4829".toCharArray()))
        assertTrue(session2.isBiometricUnlockEnabled.value)
        assertFalse(session2.isUnlocked.value)
        val session3 =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                pbkdf2Iterations = 10_000,
            )
        assertTrue(session3.isBiometricUnlockEnabled.value)

        // Disabling again then calling clearForErasure() resets back to true
        session3.setBiometricUnlockEnabled(false)
        assertFalse(session3.isBiometricUnlockEnabled.value)
        session3.clearForErasure()
        assertTrue(session3.isBiometricUnlockEnabled.value)
        assertTrue(KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }).read().biometricUnlockEnabled)
    }

    @Test
    fun `background grace defaults to 0L immediate lock and persists selected preset across restarts`() {
        val wrappingKey = testWrappingKey()
        var wallNow = 10_000_000L
        var monoNow = 500_000L

        val session1 =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                clockMillis = { wallNow },
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monoNow },
            )
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS,
            session1.backgroundGraceTimeoutMillis.value,
        )
        session1.unlockVaultWithBiometricSuccess()
        session1.configureVaultPin("7391".toCharArray())
        session1.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        assertTrue(session1.isAppUnlocked.value)

        // Default 0L locks Whole-App Lock and Private Vault immediately on background
        session1.lockSessionOnBackground()
        assertFalse(session1.isAppUnlocked.value)
        assertEquals(VaultSessionMode.LOCKED, session1.vaultSessionMode.value)

        // Unsupported preset is rejected
        assertThrows(IllegalArgumentException::class.java) {
            session1.setBackgroundGraceTimeoutMillis(15_000L)
        }

        // Persist 30s preset after unlocking and verify reload across cold restart (process death starts locked)
        session1.unlockAppWithBiometricSuccess()
        session1.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS)
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS,
            session1.backgroundGraceTimeoutMillis.value,
        )

        val session2 =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                clockMillis = { wallNow },
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monoNow },
            )
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS,
            session2.backgroundGraceTimeoutMillis.value,
        )
        assertFalse(session2.isAppUnlocked.value, "Cold restart must start with Whole-App Lock locked")

        // clearForErasure resets background grace back to 0L
        session2.clearForErasure()
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS,
            session2.backgroundGraceTimeoutMillis.value,
        )
    }

    @Test
    fun `background grace allows return within window, locks after expiry, and always locks Private Vault immediately`() {
        var wallNow = 10_000_000L
        var monoNow = 1_000_000L
        val session =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallNow },
                inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_5_MIN_MILLIS,
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monoNow },
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("7391".toCharArray())
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        session.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS)
        session.unlockVaultWithBiometricSuccess()
        session.recordBiometricVerificationForAction(allowPinConfiguration = true)
        assertEquals(VaultSessionMode.UNLOCKED_REAL, session.vaultSessionMode.value)
        assertTrue(session.isAppUnlocked.value)

        // Backgrounding locks Private Vault immediately and clears pinConfigurationAuthorized,
        // while keeping Whole-App Lock unlocked during grace.
        session.lockSessionOnBackground()
        assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
        assertTrue(session.isAppUnlocked.value)
        assertThrows(IllegalStateException::class.java) {
            session.configureVaultPin("2468".toCharArray())
        }

        // Return after 15s (within 30s grace) -> stays unlocked and clears pending grace deadline
        wallNow += 15_000L
        monoNow += 15_000L
        session.checkAutoLockOnTimeout()
        assertTrue(session.isAppUnlocked.value)

        // Staying in foreground past original 30s background deadline must NOT lock because grace was cleared on resume
        wallNow += 20_000L
        monoNow += 20_000L
        session.checkAutoLockOnTimeout()
        assertTrue(session.isAppUnlocked.value)

        // Background again, stay away 31s (> 30s grace) even if wall clock moved backward -> locks on resume
        session.lockSessionOnBackground()
        wallNow -= 60_000L
        monoNow += 31_000L
        session.checkAutoLockOnTimeout()
        assertFalse(session.isAppUnlocked.value, "Wall clock rollback must not extend monotonic background grace")
    }

    @Test
    fun `background grace is capped by remaining foreground inactivity timeout and fails closed on monotonic regression`() {
        var wallNow = 20_000_000L
        var monoNow = 2_000_000L
        val session =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallNow },
                inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monoNow },
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("7391".toCharArray())
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        session.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS)
        // Idle in foreground for 50s of 60s -> only 10s remain
        wallNow += 50_000L
        monoNow += 50_000L
        session.lockSessionOnBackground()
        assertTrue(session.isAppUnlocked.value)

        // Returning after 11s exceeds capped 10s remaining foreground limit -> locks immediately
        wallNow -= 30_000L
        monoNow += 11_000L
        session.onAppUserInteraction()
        assertFalse(session.isAppUnlocked.value, "Background grace must be capped by remaining foreground inactivity")

        // Re-unlock, arm grace, then regress monotonic clock -> fail-closed lock
        wallNow = 20_100_000L
        session.unlockAppWithBiometricSuccess()
        assertTrue(session.isAppUnlocked.value)
        session.lockSessionOnBackground()
        assertTrue(session.isAppUnlocked.value)

        monoNow -= 1_000L
        session.checkAutoLockOnTimeout()
        assertFalse(session.isAppUnlocked.value, "Monotonic clock regression must fail closed")
    }

    @Test
    fun `manual lockSession clears active grace window and storage read errors force immediate lock`() {
        var wallNow = 30_000_000L
        var monoNow = 3_000_000L
        val session =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallNow },
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monoNow },
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("7391".toCharArray())
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        session.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS)

        session.lockSessionOnBackground()
        assertTrue(session.isAppUnlocked.value)

        // Manual lockSession bypasses and clears active grace immediately
        session.lockSession()
        assertFalse(session.isAppUnlocked.value)

        // Storage read error forces 0L immediate background lock fail-closed
        val brokenStore =
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                override fun read(): VaultPinRecord = throw IOException("Simulated keystore read failure")

                override fun write(record: VaultPinRecord) = Unit

                override fun clear() = Unit
            }
        val readErrorSession =
            VaultAuthSessionManager(
                pinStore = brokenStore,
                clockMillis = { wallNow },
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monoNow },
            )
        assertTrue(readErrorSession.hasPinStorageReadError.value)
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS,
            readErrorSession.backgroundGraceTimeoutMillis.value,
        )
        readErrorSession.unlockAppWithBiometricSuccess()
        assertTrue(readErrorSession.isAppUnlocked.value)
        readErrorSession.lockSessionOnBackground()
        assertFalse(readErrorSession.isAppUnlocked.value, "Storage read error must force immediate background lock")
    }

    @Test
    fun `disabled biometric unlock rejects biometric unlock, hidden vault recovery, and pin config authorization`() {
        val session =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                configureVaultPin("4829".toCharArray(), hasExistingProtectedVaultItems = false)
                configureDecoyVaultPin("9999".toCharArray())
                setHideVaultEntryPoints(true)
                setAppLockEnabled(true)
                setBiometricUnlockEnabled(false)
                lockSession()
            }

        assertThrows(IllegalStateException::class.java) { session.unlockAppWithBiometricSuccess() }
        assertFalse(session.isAppUnlocked.value)

        assertThrows(IllegalStateException::class.java) {
            session.recoverHiddenVaultEntryPointsAfterBiometricVerification()
        }
        assertTrue(session.isHideVaultEntryPointsEnabled.value)

        assertThrows(IllegalStateException::class.java) {
            session.recordBiometricVerificationForAction(allowPinConfiguration = true)
        }
        assertThrows(IllegalStateException::class.java) {
            session.configureVaultPin("6543".toCharArray(), hasExistingProtectedVaultItems = false)
        }

        // Decoy session still cannot re-enable biometrics; UNLOCKED_REAL session can
        assertEquals(VaultSessionMode.UNLOCKED_DECOY, session.unlockVaultWithPinForMode("9999".toCharArray()))
        assertThrows(IllegalStateException::class.java) { session.setBiometricUnlockEnabled(true) }
        assertFalse(session.isBiometricUnlockEnabled.value)

        assertEquals(VaultSessionMode.UNLOCKED_REAL, session.unlockVaultWithPinForMode("4829".toCharArray()))
        session.setBiometricUnlockEnabled(true)
        assertTrue(session.isBiometricUnlockEnabled.value)
    }

    @Test
    fun `biometric opt-out guard preserves storage read error recovery and initial no-PIN bootstrap`() {
        val brokenStore =
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                override fun read(): VaultPinRecord = throw IOException("Simulated keystore read failure")

                override fun write(record: VaultPinRecord) = Unit

                override fun clear() = Unit
            }
        val readErrorSession = VaultAuthSessionManager(pinStore = brokenStore, pbkdf2Iterations = 10_000)
        assertTrue(readErrorSession.hasPinStorageReadError.value)
        readErrorSession.unlockAppWithBiometricSuccess()
        assertTrue(readErrorSession.isAppUnlocked.value)
        readErrorSession.recordBiometricVerificationForAction(allowPinConfiguration = true)
        readErrorSession.recoverHiddenVaultEntryPointsAfterBiometricVerification()

        val freshSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        assertFalse(freshSession.isPinConfigured.value)
        assertTrue(freshSession.canBootstrapInitialPin(hasExistingProtectedVaultItems = false))
        freshSession.recordBiometricVerificationForAction(allowPinConfiguration = true)
        freshSession.configureVaultPin("2468".toCharArray(), hasExistingProtectedVaultItems = false)
        assertTrue(freshSession.isPinConfigured.value)
    }

    @Test
    fun `lowering inactivity timeout clamps persisted background grace and persists across restart`() {
        val wrappingKey = testWrappingKey()
        val session1 =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                pbkdf2Iterations = 10_000,
            )
        session1.unlockVaultWithBiometricSuccess()
        session1.configureVaultPin("7391".toCharArray())
        session1.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        session1.setInactivityTimeoutMillis(VaultAuthSessionManager.INACTIVITY_TIMEOUT_5_MIN_MILLIS)
        session1.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS)
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS,
            session1.backgroundGraceTimeoutMillis.value,
        )
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS,
            session1.effectiveBackgroundGraceTimeoutMillis(),
        )

        // Lowering inactivity timeout to 1 min must clamp stored background grace to 1 min
        session1.setInactivityTimeoutMillis(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS)
        assertEquals(
            VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
            session1.inactivityTimeoutMillis.value,
        )
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_1_MIN_MILLIS,
            session1.backgroundGraceTimeoutMillis.value,
        )
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_1_MIN_MILLIS,
            session1.effectiveBackgroundGraceTimeoutMillis(),
        )

        // Persisted record reflects clamped 1 min grace across cold restart
        val session2 =
            VaultAuthSessionManager(
                pinStore = KeystoreVaultPinStore(noBackupDir = tempDir, wrappingKeyProvider = { wrappingKey }),
                pbkdf2Iterations = 10_000,
            )
        assertEquals(
            VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
            session2.inactivityTimeoutMillis.value,
        )
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_1_MIN_MILLIS,
            session2.backgroundGraceTimeoutMillis.value,
        )
    }

    @Test
    fun `effectiveBackgroundGraceTimeoutMillis and legacy record hydration clamp grace to inactivity cap`() {
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS,
            VaultAuthSessionManager.effectiveBackgroundGraceTimeoutMillis(
                backgroundGraceTimeoutMillis = VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS,
                inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
            ),
        )
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS,
            VaultAuthSessionManager.effectiveBackgroundGraceTimeoutMillis(
                backgroundGraceTimeoutMillis = VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS,
                inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
            ),
        )
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_1_MIN_MILLIS,
            VaultAuthSessionManager.effectiveBackgroundGraceTimeoutMillis(
                backgroundGraceTimeoutMillis = VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS,
                inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
            ),
        )
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS,
            VaultAuthSessionManager.effectiveBackgroundGraceTimeoutMillis(
                backgroundGraceTimeoutMillis = VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS,
                inactivityTimeoutMillis = 15_000L,
            ),
        )

        val legacyStore =
            InMemoryVaultPinStore().apply {
                write(
                    VaultPinRecord(
                        appLockEnabled = true,
                        inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
                        backgroundGraceTimeoutMillis = VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS,
                    ),
                )
            }
        val hydrated = VaultAuthSessionManager(pinStore = legacyStore, pbkdf2Iterations = 10_000)
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_1_MIN_MILLIS,
            hydrated.backgroundGraceTimeoutMillis.value,
        )
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_1_MIN_MILLIS,
            hydrated.effectiveBackgroundGraceTimeoutMillis(),
        )
    }
}

internal class ThreadRecordingDelayedVaultPinStore(
    initialRecord: VaultPinRecord = VaultPinRecord(),
    private val delayMillis: Long = 50L,
    private val readStartedLatch: CountDownLatch? = null,
    private val allowReadLatch: CountDownLatch? = null,
    private val firstWriteStartedLatch: CountDownLatch? = null,
    private val allowFirstWriteLatch: CountDownLatch? = null,
) : VaultPinStore {
    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()
    private val delegate = InMemoryVaultPinStore().apply { write(initialRecord) }
    val readThreads = CopyOnWriteArrayList<String>()
    val writeThreads = CopyOnWriteArrayList<String>()

    @Volatile
    var writeCount: Int = 0
        private set

    fun latestRecord(): VaultPinRecord = delegate.read()

    override fun read(): VaultPinRecord {
        readThreads.add(Thread.currentThread().name)
        readStartedLatch?.countDown()
        allowReadLatch?.await(5, TimeUnit.SECONDS)
        if (delayMillis > 0L) Thread.sleep(delayMillis)
        return delegate.read()
    }

    override fun write(record: VaultPinRecord) {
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
