package com.mysmsapp.privatesms.core.security

import android.os.Build
import androidx.biometric.BiometricManager
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class VaultPinStoreAndAuthSessionTest {

    @TempDir
    lateinit var tempDir: File

    private fun testWrappingKey(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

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

        val store1 = KeystoreVaultPinStore(
            noBackupDir = tempDir,
            wrappingKeyProvider = { wrappingKey },
        )
        val session1 = VaultAuthSessionManager(
            pinStore = store1,
            clockMillis = { now },
            inactivityTimeoutMillis = 5L * 60L * 1000L,
            pbkdf2Iterations = 20_000,
        )
        assertFalse(session1.isPinConfigured.value)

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
        val store2 = KeystoreVaultPinStore(
            noBackupDir = tempDir,
            wrappingKeyProvider = { wrappingKey },
        )
        val session2 = VaultAuthSessionManager(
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
        val session3 = VaultAuthSessionManager(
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
        val tampered = stateFile.readBytes().also { bytes ->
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
        assertTrue(session.unlockWithPin("12345678".toCharArray()))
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
}
