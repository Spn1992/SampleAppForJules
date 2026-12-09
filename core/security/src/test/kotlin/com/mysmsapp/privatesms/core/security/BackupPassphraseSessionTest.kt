package com.mysmsapp.privatesms.core.security

import javax.crypto.Cipher
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackupPassphraseSessionTest {

    @Test
    fun `holds zeroizable passphrase in memory and clears on backgrounding or timeout`() {
        var nowMs = 1_000_000L
        val session = BackupPassphraseSession(
            biometricVault = null,
            timeoutMs = 60_000L,
            clockEpochMs = { nowMs },
        )

        assertFalse(session.isUnlocked())
        assertNull(session.copyPassphraseChars())
        assertNull(session.copyRecoveryKeyString())

        val input = "my-strong-passphrase".toCharArray()
        session.unlockWithPassphrase(input)
        assertTrue(session.isUnlocked())
        assertTrue(session.sessionState.value.isUnlocked)

        val copied = session.copyPassphraseChars()
        assertNotNull(copied)
        assertArrayEquals("my-strong-passphrase".toCharArray(), copied)
        assertNotNull(session.copyRecoveryKeyString())

        // Zeroizing the caller's copy does not corrupt the session until clear/timeout.
        SecretMemory.zeroize(copied)
        assertArrayEquals("my-strong-passphrase".toCharArray(), session.copyPassphraseChars())

        // Advancing clock past inactivity timeout automatically clears and locks the session.
        nowMs += 60_000L
        assertFalse(session.isUnlocked())
        assertNull(session.copyPassphraseChars())
        assertNull(session.copyRecoveryKeyString())
        assertFalse(session.sessionState.value.isUnlocked)

        // Unlock again and verify onAppBackgrounded() wipes secrets immediately.
        session.unlockWithPassphrase("second-passphrase".toCharArray())
        assertTrue(session.isUnlocked())
        session.onAppBackgrounded()
        assertFalse(session.isUnlocked())
        assertNull(session.copyPassphraseChars())
        assertNull(session.copyRecoveryKeyString())
    }

    @Test
    fun `biometric enrollment invalidation clears biometric slot and falls back cleanly without crashing`() {
        var simulateInvalidated = false
        var storedInMemory: CharArray? = null

        val fakeBiometricVault = object : BiometricPassphraseVault {
            override fun hasWrappedSlot(): Boolean = storedInMemory != null

            override fun createEncryptCipher(): Cipher? = null
            override fun createDecryptCipher(): Cipher? = null

            override fun wrapPassphrase(passphrase: CharArray, authenticatedCipher: Cipher?): Boolean {
                if (simulateInvalidated) return false
                storedInMemory = passphrase.copyOf()
                return true
            }

            override fun unwrapPassphrase(authenticatedCipher: Cipher?): BiometricUnlockResult {
                if (simulateInvalidated) {
                    clearSlot()
                    return BiometricUnlockResult.InvalidatedFallbackRequired
                }
                val current = storedInMemory ?: return BiometricUnlockResult.Unavailable
                return BiometricUnlockResult.Unlocked(current.copyOf())
            }

            override fun clearSlot() {
                SecretMemory.zeroize(storedInMemory)
                storedInMemory = null
            }
        }

        val session = BackupPassphraseSession(biometricVault = fakeBiometricVault)
        assertTrue(session.enableBiometricSlot("bio-passphrase".toCharArray()))
        assertTrue(session.sessionState.value.hasBiometricSlot)

        // Normal biometric unlock restores session passphrase into memory.
        val unlockOk = session.unlockWithBiometric()
        assertTrue(unlockOk is BiometricUnlockResult.Unlocked)
        assertTrue(session.isUnlocked())
        assertArrayEquals("bio-passphrase".toCharArray(), session.copyPassphraseChars())

        // Backgrounding clears active passphrase while biometric slot remains available.
        session.onAppBackgrounded()
        assertFalse(session.isUnlocked())
        assertTrue(session.sessionState.value.hasBiometricSlot)

        // Simulate KeyPermanentlyInvalidatedException after biometric enrollment change.
        simulateInvalidated = true
        val fallback = session.unlockWithBiometric()
        assertEquals(BiometricUnlockResult.InvalidatedFallbackRequired, fallback)
        assertFalse(session.isUnlocked())
        assertFalse(session.sessionState.value.hasBiometricSlot)
        assertTrue(session.sessionState.value.biometricInvalidated)

        // Manual passphrase entry still works seamlessly after invalidation.
        session.unlockWithPassphrase("bio-passphrase".toCharArray())
        assertTrue(session.isUnlocked())
        assertFalse(session.sessionState.value.biometricInvalidated)
    }
}
