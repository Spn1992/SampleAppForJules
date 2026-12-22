package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class VaultStealthAndDecoyPinTest {
    @TempDir
    lateinit var tempDir: File

    private fun testWrappingKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `keystoreVaultPinStore encrypts stealth flag and decoy PIN with zero cleartext on disk`() {
        val dir = File(tempDir, "stealth_pin_store").apply { mkdirs() }
        val wrappingKey = testWrappingKey()
        val store = KeystoreVaultPinStore(noBackupDir = dir, wrappingKeyProvider = { wrappingKey })
        val clock = MutableClock(1_000L)

        val session =
            VaultAuthSessionManager(
                clockMillis = { clock.now },
                pbkdf2Iterations = 10_000,
                pinStore = store,
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1234".toCharArray())
        session.configureDecoyVaultPin("9999".toCharArray())
        session.setHideVaultEntryPoints(true)

        val encryptedFile = File(dir, KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME)
        assertTrue(encryptedFile.exists())
        val rawText = encryptedFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(rawText.contains("1234"))
        assertFalse(rawText.contains("9999"))
        assertFalse(rawText.contains("hideVaultEntryPoints"))
        assertFalse(rawText.contains("decoyPinHashBase64"))

        // Reload in a fresh session manager and verify encrypted state hydrates accurately.
        val reloaded =
            VaultAuthSessionManager(
                clockMillis = { clock.now },
                pbkdf2Iterations = 10_000,
                pinStore = KeystoreVaultPinStore(noBackupDir = dir, wrappingKeyProvider = { wrappingKey }),
            )
        assertTrue(reloaded.isPinConfigured.value)
        assertTrue(reloaded.isDecoyPinConfigured.value)
        assertTrue(reloaded.isHideVaultEntryPointsEnabled.value)
        assertEquals(VaultSessionMode.LOCKED, reloaded.vaultSessionMode.value)
        assertFalse(reloaded.isUnlocked.value)

        // Verify persisted decoy PIN opens UNLOCKED_DECOY and primary PIN opens UNLOCKED_REAL.
        assertEquals(VaultSessionMode.UNLOCKED_DECOY, reloaded.unlockVaultWithPinForMode("9999".toCharArray()))
        assertFalse(reloaded.isUnlocked.value)
        reloaded.lockVaultSession()
        assertEquals(VaultSessionMode.UNLOCKED_REAL, reloaded.unlockVaultWithPinForMode("1234".toCharArray()))
        assertTrue(reloaded.isUnlocked.value)
    }

    @Test
    fun `decoyPin configuration requires real unlock rejects primary match and zeroizes input`() {
        val session = VaultAuthSessionManager(pbkdf2Iterations = 10_000)

        // Cannot configure decoy PIN when locked or before primary PIN exists.
        assertThrows(IllegalStateException::class.java) {
            session.configureDecoyVaultPin("9999".toCharArray())
        }
        session.unlockVaultWithBiometricSuccess()
        assertThrows(IllegalStateException::class.java) {
            session.configureDecoyVaultPin("9999".toCharArray())
        }

        // Configure primary PIN, then verify decoy validation rejects matching primary PIN.
        session.configureVaultPin("2468".toCharArray())
        val matchingInput = "2468".toCharArray()
        assertThrows(IllegalArgumentException::class.java) {
            session.configureDecoyVaultPin(matchingInput)
        }
        assertTrue(matchingInput.all { it == '\u0000' })
        assertFalse(session.isDecoyPinConfigured.value)

        // Reject invalid length decoy PIN.
        assertThrows(IllegalArgumentException::class.java) {
            session.configureDecoyVaultPin("12".toCharArray())
        }
        assertFalse(session.isDecoyPinConfigured.value)

        // Valid decoy PIN succeeds and zeroizes input.
        val decoyInput = "8642".toCharArray()
        session.configureDecoyVaultPin(decoyInput)
        assertTrue(decoyInput.all { it == '\u0000' })
        assertTrue(session.isDecoyPinConfigured.value)

        // Decoy mode cannot reconfigure or clear decoy PIN or toggle stealth mode.
        session.lockVaultSession()
        assertEquals(VaultSessionMode.UNLOCKED_DECOY, session.unlockVaultWithPinForMode("8642".toCharArray()))
        assertFalse(session.isUnlocked.value)
        assertThrows(IllegalStateException::class.java) {
            session.configureDecoyVaultPin("5555".toCharArray())
        }
        assertThrows(IllegalStateException::class.java) {
            session.clearDecoyVaultPin()
        }
        assertThrows(IllegalStateException::class.java) {
            session.setHideVaultEntryPoints(true)
        }

        // unlockVaultWithPin (boolean real-only API) returns false for decoy PIN.
        session.lockVaultSession()
        assertFalse(session.unlockVaultWithPin("8642".toCharArray()))
        assertFalse(session.isUnlocked.value)
        assertEquals(VaultSessionMode.UNLOCKED_DECOY, session.vaultSessionMode.value)
    }

    @Test
    fun `rotating primary PIN to match decoy clears decoy PIN and biometric always unlocks real`() {
        val session = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1111".toCharArray())
        session.configureDecoyVaultPin("2222".toCharArray())
        assertTrue(session.isDecoyPinConfigured.value)

        // Unlock decoy mode, then biometric unlock must still resolve to UNLOCKED_REAL.
        session.lockVaultSession()
        assertEquals(VaultSessionMode.UNLOCKED_DECOY, session.unlockVaultWithPinForMode("2222".toCharArray()))
        session.unlockVaultWithBiometricSuccess()
        assertEquals(VaultSessionMode.UNLOCKED_REAL, session.vaultSessionMode.value)
        assertTrue(session.isUnlocked.value)

        // Updating primary PIN to match decoy PIN clears the decoy PIN.
        session.configureVaultPin("2222".toCharArray())
        assertFalse(session.isDecoyPinConfigured.value)
        session.lockVaultSession()
        assertEquals(VaultSessionMode.UNLOCKED_REAL, session.unlockVaultWithPinForMode("2222".toCharArray()))
    }

    @Test
    fun `failed PIN attempts trigger exponential backoff even with decoy configured`() {
        val clock = MutableClock(10_000L)
        val session =
            VaultAuthSessionManager(
                clockMillis = { clock.now },
                pbkdf2Iterations = 10_000,
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1234".toCharArray())
        session.configureDecoyVaultPin("5678".toCharArray())
        session.lockVaultSession()

        repeat(5) {
            assertEquals(VaultSessionMode.LOCKED, session.unlockVaultWithPinForMode("0000".toCharArray()))
        }
        assertTrue(session.remainingThrottleMillis() > 0L)
        assertTrue(session.isThrottled())
        // Throttled attempt rejects both primary and decoy PINs.
        assertEquals(VaultSessionMode.LOCKED, session.unlockVaultWithPinForMode("1234".toCharArray()))
        assertEquals(VaultSessionMode.LOCKED, session.unlockVaultWithPinForMode("5678".toCharArray()))
    }

    @Test
    fun `inactivity timeout and explicit lock reset both real and decoy sessions`() {
        val clock = MutableClock(100_000L)
        val session =
            VaultAuthSessionManager(
                clockMillis = { clock.now },
                inactivityTimeoutMillis = 60_000L,
                pbkdf2Iterations = 10_000,
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1234".toCharArray())
        session.configureDecoyVaultPin("9876".toCharArray())

        // Decoy session expires after inactivity timeout.
        session.lockVaultSession()
        assertEquals(VaultSessionMode.UNLOCKED_DECOY, session.unlockVaultWithPinForMode("9876".toCharArray()))
        clock.now += 61_000L
        session.checkVaultAutoLockOnTimeout()
        assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)

        // Explicit lockSession resets decoy session too.
        assertEquals(VaultSessionMode.UNLOCKED_DECOY, session.unlockVaultWithPinForMode("9876".toCharArray()))
        session.lockSession()
        assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
        assertFalse(session.isUnlocked.value)
    }

    @Test
    fun `recoverHiddenVaultEntryPoints restores visibility without unlocking vault`() {
        val dir = File(tempDir, "recover_stealth_store").apply { mkdirs() }
        val wrappingKey = testWrappingKey()
        val store = KeystoreVaultPinStore(noBackupDir = dir, wrappingKeyProvider = { wrappingKey })
        val session = VaultAuthSessionManager(pbkdf2Iterations = 10_000, pinStore = store)

        session.unlockVaultWithBiometricSuccess()
        session.setHideVaultEntryPoints(true)
        session.lockVaultSession()
        assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
        assertTrue(session.isHideVaultEntryPointsEnabled.value)

        session.recoverHiddenVaultEntryPointsAfterBiometricVerification()
        assertFalse(session.isHideVaultEntryPointsEnabled.value)
        assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
        assertFalse(session.isUnlocked.value)

        // Persisted across restart.
        val reloaded =
            VaultAuthSessionManager(
                pbkdf2Iterations = 10_000,
                pinStore = KeystoreVaultPinStore(noBackupDir = dir, wrappingKeyProvider = { wrappingKey }),
            )
        assertFalse(reloaded.isHideVaultEntryPointsEnabled.value)
    }

    @Test
    fun `recoverHiddenVaultEntryPointsWithPin restores visibility without unlocking vault and zeroizes input`() {
        val dir = File(tempDir, "recover_stealth_pin_store").apply { mkdirs() }
        val wrappingKey = testWrappingKey()
        val store = KeystoreVaultPinStore(noBackupDir = dir, wrappingKeyProvider = { wrappingKey })
        val session = VaultAuthSessionManager(pbkdf2Iterations = 10_000, pinStore = store)

        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1234".toCharArray())
        session.setHideVaultEntryPoints(true)
        session.lockVaultSession()
        assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
        assertTrue(session.isHideVaultEntryPointsEnabled.value)

        val pinInput = "1234".toCharArray()
        assertTrue(session.recoverHiddenVaultEntryPointsWithPin(pinInput))
        assertTrue(pinInput.all { it == '\u0000' })
        assertFalse(session.isHideVaultEntryPointsEnabled.value)
        assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
        assertFalse(session.isUnlocked.value)

        val reloaded =
            VaultAuthSessionManager(
                pbkdf2Iterations = 10_000,
                pinStore = KeystoreVaultPinStore(noBackupDir = dir, wrappingKeyProvider = { wrappingKey }),
            )
        assertFalse(reloaded.isHideVaultEntryPointsEnabled.value)
        assertEquals(VaultSessionMode.LOCKED, reloaded.vaultSessionMode.value)
    }

    @Test
    fun `recoverHiddenVaultEntryPointsWithPin rejects decoy PIN with throttling and enforces active lockout`() {
        val clock = MutableClock(10_000L)
        val session =
            VaultAuthSessionManager(
                clockMillis = { clock.now },
                pbkdf2Iterations = 10_000,
            )

        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1234".toCharArray())
        session.configureDecoyVaultPin("9999".toCharArray())
        session.setHideVaultEntryPoints(true)
        session.lockVaultSession()

        // Decoy PIN must fail verification, count toward normal throttling, zeroize input, and keep stealth active.
        val decoyInput = "9999".toCharArray()
        assertFalse(session.recoverHiddenVaultEntryPointsWithPin(decoyInput))
        assertTrue(decoyInput.all { it == '\u0000' })
        assertTrue(session.isHideVaultEntryPointsEnabled.value)
        assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
        assertFalse(session.isUnlocked.value)
        assertEquals(1, session.failedAttempts.value)
        assertTrue(session.isThrottled())

        // While throttled, even the valid primary PIN must be rejected and zeroized.
        val throttledPrimaryInput = "1234".toCharArray()
        assertFalse(session.recoverHiddenVaultEntryPointsWithPin(throttledPrimaryInput))
        assertTrue(throttledPrimaryInput.all { it == '\u0000' })
        assertTrue(session.isHideVaultEntryPointsEnabled.value)
        assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)

        // Once throttle expires, primary PIN succeeds without unlocking Private Vault.
        clock.now += session.remainingThrottleMillis() + 1_000L
        assertFalse(session.isThrottled())
        assertTrue(session.recoverHiddenVaultEntryPointsWithPin("1234".toCharArray()))
        assertFalse(session.isHideVaultEntryPointsEnabled.value)
        assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
        assertFalse(session.isUnlocked.value)
        assertEquals(0, session.failedAttempts.value)
    }

    private class MutableClock(
        var now: Long,
    )
}
