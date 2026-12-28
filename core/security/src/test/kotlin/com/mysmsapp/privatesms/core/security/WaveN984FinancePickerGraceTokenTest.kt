package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WaveN984FinancePickerGraceTokenTest {
    private fun createLockedFinanceManager(
        clock: () -> Long,
        inactivityTimeoutMillis: Long = 5L * 60L * 1000L,
    ): FinanceAuthSessionManager =
        FinanceAuthSessionManager(
            clockMillis = clock,
            inactivityTimeoutMillis = inactivityTimeoutMillis,
            pbkdf2Iterations = 10_000,
        ).apply {
            configureFinancePin("2468".toCharArray())
            setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        }

    private fun createUnlockedFinanceManager(
        clock: () -> Long,
        inactivityTimeoutMillis: Long = 5L * 60L * 1000L,
    ): FinanceAuthSessionManager =
        FinanceAuthSessionManager(
            clockMillis = clock,
            inactivityTimeoutMillis = inactivityTimeoutMillis,
            pbkdf2Iterations = 10_000,
        ).apply {
            configureFinancePin("2468".toCharArray())
            setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
        }

    @Test
    fun `armExternalPickerGraceWindow rejects locked session and never unlocks`() {
        var now = 10_000_000L
        val manager = createLockedFinanceManager(clock = { now })

        assertFalse(manager.isFinanceUnlocked.value)
        assertFalse(manager.armExternalPickerGraceWindow())
        assertFalse(manager.isFinanceUnlocked.value)
        assertTrue(manager.lockSessionOnBackground())
        assertFalse(manager.isFinanceUnlocked.value)
    }

    @Test
    fun `lockSessionOnBackground defers during active grace window including duplicate stop calls`() {
        var now = 20_000_000L
        val manager = createUnlockedFinanceManager(clock = { now })

        assertTrue(manager.armExternalPickerGraceWindow())
        // Simulate both FinancePassbookLifecycleEffects ON_STOP and MainActivity.onStop
        assertFalse(manager.lockSessionOnBackground())
        assertTrue(manager.isFinanceUnlocked.value)
        assertFalse(manager.lockSessionOnBackground())
        assertTrue(manager.isFinanceUnlocked.value)

        now += FinanceAuthSessionManager.DEFAULT_EXTERNAL_PICKER_GRACE_MILLIS - 1L
        assertTrue(manager.consumeExternalPickerGraceWindow())
        assertTrue(manager.isFinanceUnlocked.value)
    }

    @Test
    fun `consumeExternalPickerGraceWindow is single-use and restores immediate background lock`() {
        var now = 30_000_000L
        val manager = createUnlockedFinanceManager(clock = { now })

        assertTrue(manager.armExternalPickerGraceWindow())
        assertFalse(manager.lockSessionOnBackground())
        assertTrue(manager.consumeExternalPickerGraceWindow())
        // Second consume is a no-op returning false
        assertFalse(manager.consumeExternalPickerGraceWindow())

        // Next background stop must lock immediately
        assertTrue(manager.lockSessionOnBackground())
        assertFalse(manager.isFinanceUnlocked.value)
    }

    @Test
    fun `onForegroundResume clears active grace token without picker result and locks if expired`() {
        var now = 40_000_000L
        val manager = createUnlockedFinanceManager(clock = { now })

        assertTrue(manager.armExternalPickerGraceWindow())
        assertFalse(manager.lockSessionOnBackground())
        now += 10_000L
        manager.onForegroundResume()
        assertTrue(manager.isFinanceUnlocked.value)

        // Grace token was cleared on resume, so next ON_STOP locks immediately
        assertTrue(manager.lockSessionOnBackground())
        assertFalse(manager.isFinanceUnlocked.value)

        // Re-unlock, arm, stop, advance past 60s grace -> onForegroundResume locks fail-closed
        manager.unlockWithBiometricSuccess()
        assertTrue(manager.armExternalPickerGraceWindow())
        assertFalse(manager.lockSessionOnBackground())
        now += FinanceAuthSessionManager.DEFAULT_EXTERNAL_PICKER_GRACE_MILLIS
        manager.onForegroundResume()
        assertFalse(manager.isFinanceUnlocked.value)
    }

    @Test
    fun `grace window fails closed on expiration during stop, timeout check, and picker return`() {
        var now = 50_000_000L
        val manager = createUnlockedFinanceManager(clock = { now })

        // Expire before ON_STOP -> lockSessionOnBackground locks immediately
        assertTrue(manager.armExternalPickerGraceWindow())
        now += FinanceAuthSessionManager.DEFAULT_EXTERNAL_PICKER_GRACE_MILLIS
        assertTrue(manager.lockSessionOnBackground())
        assertFalse(manager.isFinanceUnlocked.value)

        // Expire after ON_STOP -> checkAutoLockOnTimeout locks
        manager.unlockWithBiometricSuccess()
        assertTrue(manager.armExternalPickerGraceWindow())
        assertFalse(manager.lockSessionOnBackground())
        assertEquals(FinanceAuthSessionManager.DEFAULT_EXTERNAL_PICKER_GRACE_MILLIS, manager.nextAutoLockDelayMillis())
        now += FinanceAuthSessionManager.DEFAULT_EXTERNAL_PICKER_GRACE_MILLIS
        manager.checkAutoLockOnTimeout()
        assertFalse(manager.isFinanceUnlocked.value)

        // Expire after ON_STOP -> consumeExternalPickerGraceWindow locks and returns false
        manager.unlockWithBiometricSuccess()
        assertTrue(manager.armExternalPickerGraceWindow())
        assertFalse(manager.lockSessionOnBackground())
        now += FinanceAuthSessionManager.DEFAULT_EXTERNAL_PICKER_GRACE_MILLIS + 1L
        assertFalse(manager.consumeExternalPickerGraceWindow())
        assertFalse(manager.isFinanceUnlocked.value)
    }

    @Test
    fun `grace window never extends inactivity timeout and rejects arming after inactivity expiry`() {
        var now = 60_000_000L
        val inactivityTimeout = 90_000L
        val manager =
            createUnlockedFinanceManager(
                clock = { now },
                inactivityTimeoutMillis = inactivityTimeout,
            )

        // 75s elapsed out of 90s inactivity -> only 15s left; 60s grace must be clamped to 15s
        now += 75_000L
        assertTrue(manager.armExternalPickerGraceWindow(graceMillis = 60_000L))
        assertFalse(manager.lockSessionOnBackground())
        assertEquals(15_000L, manager.nextAutoLockDelayMillis())

        // 15s later (90s total inactivity) -> must lock even though only 15s of 60s grace elapsed
        now += 15_000L
        assertFalse(manager.consumeExternalPickerGraceWindow())
        assertFalse(manager.isFinanceUnlocked.value)

        // Re-unlock, advance past inactivity without calling onUserInteraction -> arming fails closed and locks
        manager.unlockWithBiometricSuccess()
        now += inactivityTimeout
        assertFalse(manager.armExternalPickerGraceWindow())
        assertFalse(manager.isFinanceUnlocked.value)
    }

    @Test
    fun `explicit lockSession and clearForErasure lock immediately and invalidate active grace token`() {
        var now = 70_000_000L
        val manager = createUnlockedFinanceManager(clock = { now })

        assertTrue(manager.armExternalPickerGraceWindow())
        manager.lockSession()
        assertFalse(manager.isFinanceUnlocked.value)
        assertFalse(manager.consumeExternalPickerGraceWindow())

        manager.unlockWithBiometricSuccess()
        assertTrue(manager.armExternalPickerGraceWindow())
        manager.clearForErasure()
        assertFalse(manager.isFinanceUnlocked.value)
        assertFalse(manager.consumeExternalPickerGraceWindow())
    }
}
