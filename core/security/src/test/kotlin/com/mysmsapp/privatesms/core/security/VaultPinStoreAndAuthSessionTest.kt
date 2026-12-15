package com.mysmsapp.privatesms.core.security

import android.os.Build
import androidx.biometric.BiometricManager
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

        session1.unlockWithBiometricSuccess()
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
        assertFalse(session2.unlockWithPin(wrongBuffer))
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
        assertFalse(session3.unlockWithPin("482915".toCharArray()))

        // Advance past 2s backoff -> correct PIN unlocks and resets throttle
        now += 3_000L
        assertTrue(session3.unlockWithPin("482915".toCharArray()))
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
        session.unlockWithBiometricSuccess()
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
        assertTrue(session.unlockWithPin("12345678".toCharArray()))
    }

    @Test
    fun `configureVaultPin rejects calls while locked on fresh and existing PINs`() {
        // Bypass path 1: fresh locked session with no PIN configured
        val sessionA =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                pbkdf2Iterations = 10_000,
            )
        val blockedFirstPin = "1234".toCharArray()
        assertThrows(IllegalStateException::class.java) {
            sessionA.configureVaultPin(blockedFirstPin)
        }
        assertTrue(blockedFirstPin.all { it == '\u0000' })
        assertFalse(sessionA.isPinConfigured.value)
        assertFalse(sessionA.isUnlocked.value)
        assertFalse(sessionA.unlockWithPin("1234".toCharArray()))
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
        sessionB.unlockWithBiometricSuccess()
        sessionB.configureVaultPin("9876".toCharArray())
        assertTrue(sessionB.isPinConfigured.value)
        sessionB.lockSession()

        // Record a failed attempt so throttle counters are non-zero
        assertFalse(sessionB.unlockWithPin("0000".toCharArray()))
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
        assertFalse(sessionB.unlockWithPin("1234".toCharArray()))
        now += 5_000L
        assertTrue(sessionB.unlockWithPin("9876".toCharArray()))
        assertTrue(sessionB.isUnlocked.value)
        sessionB.configureVaultPin("8642".toCharArray())
        sessionB.lockSession()
        assertTrue(sessionB.unlockWithPin("8642".toCharArray()))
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
        assertFalse(session.unlockWithPin("1234".toCharArray()))
        assertFalse(session.isUnlocked.value)
        assertTrue(session.hasPinStorageReadError.value)

        // Biometric / device-credential recovery unlocks session and allows configuring a new PIN
        shouldThrowOnRead = false
        session.unlockWithBiometricSuccess()
        assertTrue(session.isUnlocked.value)
        session.configureVaultPin("5678".toCharArray())
        assertFalse(session.hasPinStorageReadError.value)
        assertTrue(session.isPinConfigured.value)
        session.lockSession()
        assertTrue(session.unlockWithPin("5678".toCharArray()))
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

        session1.unlockWithBiometricSuccess()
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

        // Unlocking with PIN unlocks Vault and App Lock
        assertTrue(session2.unlockWithPin("5678".toCharArray()))
        assertTrue(session2.isUnlocked.value)
        assertTrue(session2.isAppUnlocked.value)

        // Re-unlock via biometrics then lockSession() (e.g. MainActivity.onStop()) locks Vault and App Lock
        session2.unlockWithBiometricSuccess()
        assertTrue(session2.isAppUnlocked.value)

        session2.lockSession()
        assertFalse(session2.isUnlocked.value)
        assertFalse(session2.isAppUnlocked.value)
        assertTrue(session2.isAppLockEnabled.value)

        // Disabling persists across restart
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

        appLockedSession.unlockWithBiometricSuccess()
        appLockedSession.configureVaultPin("8765".toCharArray())
        assertTrue(appLockedSession.isPinConfigured.value)
    }

    @Test
    fun `lockVaultSession locks only vault without locking whole-app session`() {
        val session =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockWithBiometricSuccess()
                configureVaultPin("1122".toCharArray())
                setAppLockEnabled(true)
                unlockWithBiometricSuccess()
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
                unlockWithBiometricSuccess()
                // Navigating out of Vault leaves only App unlocked
                lockVaultSession()
            }
        assertFalse(session.isUnlocked.value)
        assertTrue(session.isAppUnlocked.value)

        // Activity before timeout refreshes lastActivityMillis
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
        session.unlockWithBiometricSuccess()
        session.lockVaultSession()
        now += timeout + 1L
        session.onUserInteraction()
        assertFalse(session.isUnlocked.value)
        assertFalse(session.isAppUnlocked.value)
    }

    @Test
    fun `app lock unlock and one-shot credential verification never unlock private vault`() {
        var now = 200_000_000L
        val session =
            VaultAuthSessionManager(
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("3579".toCharArray())
                setAppLockEnabled(true)
                lockSession()
            }
        assertFalse(session.isUnlocked.value)
        assertFalse(session.isAppUnlocked.value)

        // Unlocking App Lock via biometric keeps Private Vault locked
        session.unlockAppLockWithBiometricSuccess()
        assertTrue(session.isAppUnlocked.value)
        assertFalse(session.isUnlocked.value)

        // Unlocking App Lock via PIN keeps Private Vault locked
        session.lockSession()
        assertTrue(session.unlockAppLockWithPin("3579".toCharArray()))
        assertTrue(session.isAppUnlocked.value)
        assertFalse(session.isUnlocked.value)

        // One-shot biometric verification (e.g. Backup recovery key / disabling App Lock) keeps Vault locked
        session.lockSession()
        session.verifyBiometricSuccess()
        assertFalse(session.isUnlocked.value)
        assertFalse(session.isAppUnlocked.value)

        // One-shot PIN verification (e.g. Backup recovery key) verifies and zeroizes PIN without unlocking Vault or App Lock
        val recoveryPin = "3579".toCharArray()
        assertTrue(session.verifyPin(recoveryPin))
        assertTrue(recoveryPin.all { it == '\u0000' })
        assertFalse(session.isUnlocked.value)
        assertFalse(session.isAppUnlocked.value)

        // One-shot biometric PIN-change authorization permits configureVaultPin once without unlocking Private Vault
        session.verifyBiometricSuccess(allowPinConfiguration = true)
        assertFalse(session.isUnlocked.value)
        session.configureVaultPin("8642".toCharArray())
        assertFalse(session.isUnlocked.value)
        // Authorization is consumed after configureVaultPin; second call while locked must fail
        assertThrows(IllegalStateException::class.java) {
            session.configureVaultPin("1357".toCharArray())
        }
        assertTrue(session.verifyPin("8642".toCharArray()))
    }

    @Test
    fun `vault and app lock track independent inactivity timestamps`() {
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
        session.unlockAppLockWithBiometricSuccess()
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
}
