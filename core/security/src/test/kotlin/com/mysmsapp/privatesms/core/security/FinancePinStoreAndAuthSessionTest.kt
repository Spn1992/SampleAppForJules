package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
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
        session.unlockWithBiometricSuccess()
        assertTrue(session.isFinanceUnlocked.value)
        now += 5L * 60L * 1000L + 1L
        session.checkAutoLockOnTimeout()
        assertFalse(session.isFinanceUnlocked.value)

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
}
