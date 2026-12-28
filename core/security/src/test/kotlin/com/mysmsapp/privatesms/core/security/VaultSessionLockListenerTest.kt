package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class VaultSessionLockListenerTest {
    private fun createConfiguredSession(clockMillis: () -> Long): VaultAuthSessionManager {
        val session =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = clockMillis,
                inactivityTimeoutMillis = VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS,
                pbkdf2Iterations = 10_000,
            )
        session.unlockVaultWithBiometricSuccess()
        session.configureVaultPin("1234".toCharArray())
        session.configureDecoyVaultPin("9999".toCharArray())
        return session
    }

    @Test
    fun `lock listeners fire on explicit lock, decoy switch, failed PIN, and erasure`() {
        var now = 1_000_000L
        val session = createConfiguredSession { now }
        val notifications = AtomicInteger(0)
        val listener: () -> Unit = { notifications.incrementAndGet() }

        VaultAuthSessionManager.registerLockListener(listener)
        try {
            // Unlocking into real mode does not fire lock listeners.
            session.unlockVaultWithBiometricSuccess()
            assertEquals(0, notifications.get())

            session.lockVaultSession()
            assertEquals(1, notifications.get())

            session.unlockVaultWithBiometricSuccess()
            session.lockSession()
            assertEquals(2, notifications.get())

            // Switching from UNLOCKED_REAL to UNLOCKED_DECOY fires lock listeners immediately.
            session.unlockVaultWithBiometricSuccess()
            assertEquals(VaultSessionMode.UNLOCKED_DECOY, session.unlockVaultWithPinForMode("9999".toCharArray()))
            assertEquals(3, notifications.get())

            // Failed PIN from UNLOCKED_REAL locks the vault and fires lock listeners.
            session.unlockVaultWithBiometricSuccess()
            assertEquals(VaultSessionMode.LOCKED, session.unlockVaultWithPinForMode("0000".toCharArray()))
            assertEquals(4, notifications.get())

            // clearForErasure fires lock listeners.
            now += 10_000L
            session.unlockVaultWithBiometricSuccess()
            session.clearForErasure()
            assertEquals(5, notifications.get())

            // Unregistered listener receives no further notifications.
            VaultAuthSessionManager.unregisterLockListener(listener)
            session.lockVaultSession()
            assertEquals(5, notifications.get())
        } finally {
            VaultAuthSessionManager.unregisterLockListener(listener)
        }
    }

    @Test
    fun `lock listeners fire on all inactivity timeout paths`() {
        var now = 2_000_000L
        val session = createConfiguredSession { now }
        val notifications = AtomicInteger(0)
        val listener: () -> Unit = { notifications.incrementAndGet() }

        VaultAuthSessionManager.registerLockListener(listener)
        try {
            session.unlockVaultWithBiometricSuccess()
            now += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS
            session.checkVaultAutoLockOnTimeout()
            assertEquals(1, notifications.get())
            assertFalse(session.isUnlocked.value)

            session.unlockVaultWithBiometricSuccess()
            now += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS
            session.checkAutoLockOnTimeout()
            assertEquals(2, notifications.get())
            assertFalse(session.isUnlocked.value)

            session.unlockVaultWithBiometricSuccess()
            now += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS + 1L
            session.onVaultUserInteraction()
            assertEquals(3, notifications.get())
            assertFalse(session.isUnlocked.value)

            session.unlockVaultWithBiometricSuccess()
            now += VaultAuthSessionManager.INACTIVITY_TIMEOUT_1_MIN_MILLIS + 1L
            session.onUserInteraction()
            assertEquals(4, notifications.get())
            assertFalse(session.isUnlocked.value)
        } finally {
            VaultAuthSessionManager.unregisterLockListener(listener)
        }
    }

    @Test
    fun `lock listeners isolate exceptions and run outside state lock`() {
        var now = 3_000_000L
        val session = createConfiguredSession { now }
        val executor = Executors.newSingleThreadExecutor()
        val healthyCount = AtomicInteger(0)
        val crossThreadStateLockAcquired = CountDownLatch(1)

        val throwingListener: () -> Unit = { error("Simulated listener failure") }
        val healthyListener: () -> Unit = {
            healthyCount.incrementAndGet()
            val future =
                executor.submit {
                    // Acquires VaultAuthSessionManager's internal state lock from another thread;
                    // would deadlock if notifyLockListeners ran while holding the state lock.
                    session.nextAutoLockDelayMillis()
                    crossThreadStateLockAcquired.countDown()
                }
            future.get(2L, TimeUnit.SECONDS)
        }

        VaultAuthSessionManager.registerLockListener(throwingListener)
        VaultAuthSessionManager.registerLockListener(healthyListener)
        try {
            session.unlockVaultWithBiometricSuccess()
            session.lockVaultSession()

            assertFalse(session.isUnlocked.value)
            assertEquals(VaultSessionMode.LOCKED, session.vaultSessionMode.value)
            assertEquals(1, healthyCount.get())
            assertTrue(
                crossThreadStateLockAcquired.await(2L, TimeUnit.SECONDS),
                "Lock listener must execute outside VaultAuthSessionManager state lock",
            )
        } finally {
            VaultAuthSessionManager.unregisterLockListener(throwingListener)
            VaultAuthSessionManager.unregisterLockListener(healthyListener)
            executor.shutdownNow()
        }
    }
}
