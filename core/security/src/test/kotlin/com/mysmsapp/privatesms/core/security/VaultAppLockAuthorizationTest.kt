package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun `expired App Lock inactivity and background grace deadlines block privileged mutators`() {
        var nowWall = 100_000L
        var nowMonotonic = 1_000L
        val session =
            VaultAuthSessionManager(
                clockMillis = { nowWall },
                inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { nowMonotonic },
            )
        session.configureVaultPin("123456".toCharArray())
        session.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS)
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        assertTrue(session.isAppUnlocked.value)

        // Expire App Lock inactivity without calling checkAppLockAutoLockOnTimeout()
        nowWall += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS
        assertThrows(IllegalStateException::class.java) { session.setAppLockEnabled(enabled = false) }
        assertFalse(session.isAppUnlocked.value)
        assertTrue(session.isAppLockEnabled.value)

        // Re-unlock, then expire background grace without calling checkAppLockAutoLockOnTimeout()
        assertTrue(session.unlockAppWithPin("123456".toCharArray()))
        session.lockSessionOnBackground()
        nowMonotonic += VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS
        assertThrows(IllegalStateException::class.java) {
            session.setInactivityTimeoutMillis(VaultAuthSessionManager.INACTIVITY_TIMEOUT_15_MIN_MILLIS)
        }
        assertFalse(session.isAppUnlocked.value)
        assertEquals(VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS, session.inactivityTimeoutMillis.value)

        // Re-unlock, expire background grace again, and verify grace setter & unlockCurrentSession=true fail closed
        assertTrue(session.unlockAppWithPin("123456".toCharArray()))
        session.lockSessionOnBackground()
        nowMonotonic += VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS
        assertThrows(IllegalStateException::class.java) {
            session.setBackgroundGraceTimeoutMillis(VaultAuthSessionManager.BACKGROUND_GRACE_5_MIN_MILLIS)
        }
        assertThrows(IllegalStateException::class.java) {
            session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        }
        assertEquals(
            VaultAuthSessionManager.BACKGROUND_GRACE_30_SEC_MILLIS,
            session.backgroundGraceTimeoutMillis.value,
        )
        // Re-arming lock while expired/locked remains allowed
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = false)
        assertTrue(session.isAppLockEnabled.value)
        assertFalse(session.isAppUnlocked.value)
    }

    @Test
    fun `expired Vault inactivity deadline blocks vault mutators and notifies lock listeners`() {
        var nowWall = 200_000L
        val session =
            VaultAuthSessionManager(
                clockMillis = { nowWall },
                inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
                pbkdf2Iterations = 10_000,
            )
        session.configureVaultPin("123456".toCharArray())
        session.configureDecoyVaultPin("999999".toCharArray())

        val lockCallbacks = AtomicInteger(0)
        val listener: () -> Unit = {
            // Re-entering session state inside listener verifies invocation happens outside sessionCore lock.
            assertFalse(session.isUnlocked.value)
            lockCallbacks.incrementAndGet()
        }
        VaultAuthSessionManager.registerLockListener(listener)
        try {
            // 1. setHideVaultEntryPoints
            nowWall += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS
            assertThrows(IllegalStateException::class.java) { session.setHideVaultEntryPoints(true) }
            assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
            assertFalse(session.isHideVaultEntryPointsEnabled.value)
            assertEquals(1, lockCallbacks.get())

            // 2. configureVaultPin
            assertTrue(session.unlockVaultWithPin("123456".toCharArray()))
            nowWall += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS
            assertThrows(IllegalStateException::class.java) { session.configureVaultPin("654321".toCharArray()) }
            assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
            assertEquals(2, lockCallbacks.get())

            // 3. configureDecoyVaultPin
            assertTrue(session.unlockVaultWithPin("123456".toCharArray()))
            nowWall += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS
            assertThrows(IllegalStateException::class.java) { session.configureDecoyVaultPin("888888".toCharArray()) }
            assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
            assertEquals(3, lockCallbacks.get())

            // 4. clearDecoyVaultPin
            assertTrue(session.unlockVaultWithPin("123456".toCharArray()))
            nowWall += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS
            assertThrows(IllegalStateException::class.java) { session.clearDecoyVaultPin() }
            assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
            assertTrue(session.isDecoyPinConfigured.value)
            assertEquals(4, lockCallbacks.get())
        } finally {
            VaultAuthSessionManager.unregisterLockListener(listener)
        }
    }
}
