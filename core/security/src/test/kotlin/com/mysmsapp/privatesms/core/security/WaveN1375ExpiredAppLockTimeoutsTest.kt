package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class WaveN1375ExpiredAppLockTimeoutsTest {
    @Test
    fun `enforceExpiredAppLockTimeouts preserves armed grace within window and locks once monotonic grace expires`() {
        var wallClock = 10_000_000L
        var monotonicClock = 500_000L
        val session =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallClock },
                inactivityTimeoutMillis = 5L * 60L * 1000L,
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monotonicClock },
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1234".toCharArray())
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        session.setBackgroundGraceTimeoutMillis(30_000L)
        assertTrue(session.unlockAppWithPin("1234".toCharArray()))

        session.lockSessionOnBackground()

        // Within grace window: calling enforceExpiredAppLockTimeouts keeps session unlocked and preserves deadline.
        wallClock += 10_000L
        monotonicClock += 10_000L
        session.enforceExpiredAppLockTimeouts()
        assertTrue(session.isAppUnlocked.value)

        // Past monotonic grace deadline (still well before 5m inactivity): deadline was preserved and now locks.
        wallClock += 21_000L
        monotonicClock += 21_000L
        session.enforceExpiredAppLockTimeouts()
        assertFalse(session.isAppUnlocked.value)
    }

    @Test
    fun `enforceExpiredAppLockTimeouts locks immediately on monotonic clock regression`() {
        var wallClock = 10_000_000L
        var monotonicClock = 500_000L
        val session =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallClock },
                inactivityTimeoutMillis = 5L * 60L * 1000L,
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monotonicClock },
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1234".toCharArray())
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        session.setBackgroundGraceTimeoutMillis(30_000L)
        assertTrue(session.unlockAppWithPin("1234".toCharArray()))

        session.lockSessionOnBackground()

        // Monotonic clock regresses below armed timestamp -> fail closed.
        monotonicClock -= 1L
        session.enforceExpiredAppLockTimeouts()
        assertFalse(session.isAppUnlocked.value)
    }

    @Test
    fun `enforceExpiredAppLockTimeouts locks when wall-clock inactivity expires while backgrounded`() {
        var wallClock = 10_000_000L
        var monotonicClock = 500_000L
        val session =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallClock },
                inactivityTimeoutMillis = 60_000L,
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monotonicClock },
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1234".toCharArray())
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        session.setBackgroundGraceTimeoutMillis(30_000L)
        assertTrue(session.unlockAppWithPin("1234".toCharArray()))

        session.lockSessionOnBackground()

        // Monotonic clock only advances 10s (still within 30s grace), but wall clock advances past 60s inactivity.
        monotonicClock += 10_000L
        wallClock += 60_000L
        session.enforceExpiredAppLockTimeouts()
        assertFalse(session.isAppUnlocked.value)
    }

    @Test
    fun `checkAppLockAutoLockOnTimeout still clears armed background grace when called within grace`() {
        var wallClock = 10_000_000L
        var monotonicClock = 500_000L
        val session =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallClock },
                inactivityTimeoutMillis = 5L * 60L * 1000L,
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monotonicClock },
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1234".toCharArray())
        session.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        session.setBackgroundGraceTimeoutMillis(30_000L)
        assertTrue(session.unlockAppWithPin("1234".toCharArray()))

        session.lockSessionOnBackground()

        // Foreground resume within grace clears the armed grace deadline.
        wallClock += 10_000L
        monotonicClock += 10_000L
        session.checkAppLockAutoLockOnTimeout()
        assertTrue(session.isAppUnlocked.value)

        // Advancing past the original 30s grace (still under 5m inactivity) does not lock because foreground cleared grace.
        wallClock += 31_000L
        monotonicClock += 31_000L
        session.enforceExpiredAppLockTimeouts()
        assertTrue(session.isAppUnlocked.value)
    }

    @Test
    fun `enforceExpiredAppLockTimeouts keeps fail-closed state on storage read error`() {
        val failingStore =
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                override fun read(): VaultPinRecord = throw IOException("Simulated unreadable store")

                override fun write(record: VaultPinRecord) = Unit

                override fun clear() = Unit
            }
        val session = VaultAuthSessionManager(pinStore = failingStore, pbkdf2Iterations = 10_000)

        session.enforceExpiredAppLockTimeouts()

        assertTrue(session.hasPinStorageReadError.value)
        assertFalse(session.isAppUnlocked.value)
    }
}
