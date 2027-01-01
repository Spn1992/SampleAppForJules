package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.GeneralSecurityException

class VaultAppLockAuthorizationTest {
    @Test
    fun `setAppLockEnabled blocks disabling or unlocking while App Lock is enabled and locked`() {
        val session = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("123456".toCharArray())
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = false)
        assertTrue(session.isAppLockEnabled.value)
        assertFalse(session.isAppUnlocked.value)

        // Disabling while locked must fail closed
        assertThrows(IllegalStateException::class.java) {
            session.setAppLockEnabled(enabled = false, unlockCurrentSession = false)
        }
        assertTrue(session.isAppLockEnabled.value)
        assertFalse(session.isAppUnlocked.value)

        // Unlocking via unlockCurrentSession = true while locked must fail closed
        assertThrows(IllegalStateException::class.java) {
            session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        }
        assertTrue(session.isAppLockEnabled.value)
        assertFalse(session.isAppUnlocked.value)

        // Re-arming lock while locked remains allowed and stays locked
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = false)
        assertTrue(session.isAppLockEnabled.value)
        assertFalse(session.isAppUnlocked.value)

        // Authenticated unlock allows disabling App Lock
        assertTrue(session.unlockAppWithPin("123456".toCharArray()))
        session.setAppLockEnabled(enabled = false)
        assertFalse(session.isAppLockEnabled.value)
        assertTrue(session.isAppUnlocked.value)
    }

    @Test
    fun `setAppLockEnabled allows initial setup with unlockCurrentSession true when hydrated and unenabled`() {
        var now = 50_000_000L
        val session =
            VaultAuthSessionManager(
                clockMillis = { now },
                inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
                pbkdf2Iterations = 10_000,
            )
        assertTrue(session.isAuthStateHydrated.value)
        assertFalse(session.isAppLockEnabled.value)
        assertFalse(session.isAppUnlocked.value)

        session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        assertTrue(session.isAppLockEnabled.value)
        assertTrue(session.isAppUnlocked.value)

        // lastAppActivityMillis was refreshed when enabling with unlockCurrentSession = true
        now += 30_000L
        session.checkAppLockAutoLockOnTimeout()
        assertTrue(session.isAppUnlocked.value)

        now += 30_000L
        session.checkAppLockAutoLockOnTimeout()
        assertFalse(session.isAppUnlocked.value)
    }

    @Test
    fun `timeout setters reject locked App Lock sessions and allow unenabled or unlocked sessions`() {
        val session = VaultAuthSessionManager(pbkdf2Iterations = 10_000)

        // Allowed when hydrated, error-free, and App Lock is not enabled
        session.setInactivityTimeoutMillis(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS)
        session.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS)
        assertEquals(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS, session.inactivityTimeoutMillis.value)
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS,
            session.backgroundGraceTimeoutMillis.value,
        )

        // Enable App Lock without unlocking -> locked session cannot mutate timeouts
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = false)
        assertFalse(session.isAppUnlocked.value)

        assertThrows(IllegalStateException::class.java) {
            session.setInactivityTimeoutMillis(VaultAuthSessionManager.INACTIVITY_TIMEOUT_30_MIN_MILLIS)
        }
        assertThrows(IllegalStateException::class.java) {
            session.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS)
        }
        assertEquals(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS, session.inactivityTimeoutMillis.value)
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS,
            session.backgroundGraceTimeoutMillis.value,
        )

        // Unlocking App Lock allows mutating timeouts again
        session.unlockAppWithBiometricSuccess()
        session.setInactivityTimeoutMillis(VaultAuthSessionManager.INACTIVITY_TIMEOUT_15_MIN_MILLIS)
        session.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_1_MIN_MILLIS)
        assertEquals(VaultAuthSessionManager.INACTIVITY_TIMEOUT_15_MIN_MILLIS, session.inactivityTimeoutMillis.value)
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_1_MIN_MILLIS,
            session.backgroundGraceTimeoutMillis.value,
        )
    }

    @Test
    fun `setAppLockEnabled and timeout setters fail closed during pin storage read error`() {
        val failingStore =
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                override fun read(): VaultPinRecord = throw GeneralSecurityException("Simulated Keystore read failure")

                override fun write(record: VaultPinRecord) = Unit

                override fun clear() = Unit
            }

        val session =
            VaultAuthSessionManager(
                pinStore = failingStore,
                pbkdf2Iterations = 10_000,
            )
        assertTrue(session.hasPinStorageReadError.value)
        assertTrue(session.isAppLockEnabled.value)
        assertFalse(session.isAppUnlocked.value)

        assertThrows(IllegalStateException::class.java) {
            session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        }
        assertThrows(IllegalStateException::class.java) {
            session.setAppLockEnabled(enabled = false, unlockCurrentSession = false)
        }
        assertThrows(IllegalStateException::class.java) {
            session.setInactivityTimeoutMillis(VaultAuthSessionManager.INACTIVITY_TIMEOUT_30_MIN_MILLIS)
        }
        assertThrows(IllegalStateException::class.java) {
            session.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS)
        }
        assertTrue(session.isAppLockEnabled.value)
        assertFalse(session.isAppUnlocked.value)

        // Fail-closed re-enablement remains allowed during storage read error
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = false)
        assertTrue(session.isAppLockEnabled.value)
        assertFalse(session.isAppUnlocked.value)

        // Even after biometric recovery, timeout setters remain blocked while storage read error persists
        session.unlockAppWithBiometricSuccess()
        assertTrue(session.isAppUnlocked.value)
        assertThrows(IllegalStateException::class.java) {
            session.setInactivityTimeoutMillis(VaultAuthSessionManager.INACTIVITY_TIMEOUT_30_MIN_MILLIS)
        }
        assertThrows(IllegalStateException::class.java) {
            session.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS)
        }
    }
}
