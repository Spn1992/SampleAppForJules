package com.mysmsapp.privatesms.core.notifications

import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class WaveN1375BackgroundLockDeadlinesTest {
    @Test
    fun `isWholeAppLocked stays unlocked within active grace without clearing deadline and locks after monotonic expiry`() {
        val wallClock = AtomicLong(10_000_000L)
        val monotonicClock = AtomicLong(500_000L)
        val vaultManager =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallClock.get() },
                inactivityTimeoutMillis = 5L * 60L * 1000L,
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monotonicClock.get() },
            )
        vaultManager.unlockVaultWithBiometricSuccess()
        vaultManager.configureVaultPin("1234".toCharArray())
        vaultManager.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        vaultManager.setBackgroundGraceTimeoutMillis(30_000L)
        assertTrue(vaultManager.unlockAppWithPin("1234".toCharArray()))

        vaultManager.lockSessionOnBackground()
        // Immediate check (like AppForegroundActivityTracker right after lockSessionOnBackground) must stay unlocked and keep deadline.
        assertFalse(vaultManager.isWholeAppLocked())

        wallClock.addAndGet(10_000L)
        monotonicClock.addAndGet(10_000L)
        assertFalse(vaultManager.isWholeAppLocked())
        assertFalse(NotificationPrivacyLockSupport.isWholeAppLocked { vaultManager })

        wallClock.addAndGet(31_000L)
        monotonicClock.addAndGet(31_000L)
        assertTrue(vaultManager.isWholeAppLocked())
        assertTrue(NotificationPrivacyLockSupport.isWholeAppLocked { vaultManager })
    }

    @Test
    fun `isWholeAppLocked returns true when monotonic clock regresses while backgrounded`() {
        val wallClock = AtomicLong(10_000_000L)
        val monotonicClock = AtomicLong(500_000L)
        val vaultManager =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallClock.get() },
                inactivityTimeoutMillis = 5L * 60L * 1000L,
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monotonicClock.get() },
            )
        vaultManager.unlockVaultWithBiometricSuccess()
        vaultManager.configureVaultPin("1234".toCharArray())
        vaultManager.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        vaultManager.setBackgroundGraceTimeoutMillis(30_000L)
        assertTrue(vaultManager.unlockAppWithPin("1234".toCharArray()))

        vaultManager.lockSessionOnBackground()
        assertFalse(vaultManager.isWholeAppLocked())

        monotonicClock.addAndGet(-5L)
        assertTrue(vaultManager.isWholeAppLocked())
        assertTrue(NotificationPrivacyLockSupport.isWholeAppLocked { vaultManager })
    }

    @Test
    fun `isWholeAppLocked returns true when wall-clock inactivity expires while backgrounded`() {
        val wallClock = AtomicLong(10_000_000L)
        val monotonicClock = AtomicLong(500_000L)
        val vaultManager =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { wallClock.get() },
                inactivityTimeoutMillis = 60_000L,
                pbkdf2Iterations = 10_000,
                elapsedRealtimeMillis = { monotonicClock.get() },
            )
        vaultManager.unlockVaultWithBiometricSuccess()
        vaultManager.configureVaultPin("1234".toCharArray())
        vaultManager.setAppLockEnabled(enabled = true, unlockCurrentSession = true)
        vaultManager.setBackgroundGraceTimeoutMillis(30_000L)
        assertTrue(vaultManager.unlockAppWithPin("1234".toCharArray()))

        vaultManager.lockSessionOnBackground()
        assertFalse(vaultManager.isWholeAppLocked())

        // Wall-clock inactivity expires even though monotonic grace has not yet reached 30s.
        monotonicClock.addAndGet(10_000L)
        wallClock.addAndGet(61_000L)
        assertTrue(vaultManager.isWholeAppLocked())
        assertTrue(NotificationPrivacyLockSupport.isWholeAppLocked { vaultManager })
    }

    @Test
    fun `isFinanceLocked stays unlocked within external picker grace and locks once picker grace expires`() {
        val financeWallClock = AtomicLong(20_000_000L)
        val financeManager =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                clockMillis = { financeWallClock.get() },
                inactivityTimeoutMillis = 5L * 60L * 1000L,
                pbkdf2Iterations = 10_000,
            )
        financeManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        assertTrue(financeManager.armExternalPickerGraceWindow(60_000L))
        assertFalse(financeManager.lockSessionOnBackground())

        // Within external picker grace: stays unlocked and preserves armed deadline.
        financeWallClock.addAndGet(30_000L)
        assertFalse(financeManager.isFinanceLocked())
        assertFalse(NotificationPrivacyLockSupport.isFinanceLocked { financeManager })

        // Past 60s external picker grace: locks immediately.
        financeWallClock.addAndGet(31_000L)
        assertTrue(financeManager.isFinanceLocked())
        assertTrue(NotificationPrivacyLockSupport.isFinanceLocked { financeManager })
    }

    @Test
    fun `isFinanceLocked returns true once wall-clock inactivity expires while backgrounded`() {
        val financeWallClock = AtomicLong(20_000_000L)
        val financeManager =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                clockMillis = { financeWallClock.get() },
                inactivityTimeoutMillis = 120_000L,
                pbkdf2Iterations = 10_000,
            )
        financeManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        assertTrue(financeManager.armExternalPickerGraceWindow(300_000L))
        assertFalse(financeManager.lockSessionOnBackground())

        financeWallClock.addAndGet(60_000L)
        assertFalse(financeManager.isFinanceLocked())

        // Past 120s inactivity timeout while backgrounded.
        financeWallClock.addAndGet(61_000L)
        assertTrue(financeManager.isFinanceLocked())
        assertTrue(NotificationPrivacyLockSupport.isFinanceLocked { financeManager })
    }
}
