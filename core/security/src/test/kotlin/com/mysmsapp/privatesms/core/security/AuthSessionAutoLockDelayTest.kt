package com.mysmsapp.privatesms.core.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AuthSessionAutoLockDelayTest {
    @Test
    fun `VaultAuthSessionManager nextAutoLockDelayMillis returns null when locked, remaining delay when unlocked, and 0 when expired`() {
        var now = 10_000_000L
        val timeoutMs = 5L * 60L * 1000L
        val session =
            VaultAuthSessionManager(
                pinStore = InMemoryVaultPinStore(),
                clockMillis = { now },
                inactivityTimeoutMillis = timeoutMs,
                pbkdf2Iterations = 10_000,
            )

        assertNull(session.nextAutoLockDelayMillis())

        session.unlockVaultWithBiometricSuccess()
        assertEquals(timeoutMs, session.nextAutoLockDelayMillis())

        now += 60_000L
        assertEquals(timeoutMs - 60_000L, session.nextAutoLockDelayMillis())

        now += timeoutMs
        assertEquals(0L, session.nextAutoLockDelayMillis())

        session.lockSession()
        assertNull(session.nextAutoLockDelayMillis())
    }

    @Test
    fun `FinanceAuthSessionManager nextAutoLockDelayMillis tracks lock state and remaining timeout`() {
        var now = 20_000_000L
        val timeoutMs = 5L * 60L * 1000L
        val session =
            FinanceAuthSessionManager(
                pinStore = InMemoryFinancePinStore(),
                clockMillis = { now },
                inactivityTimeoutMillis = timeoutMs,
                pbkdf2Iterations = 10_000,
            )
        session.configureFinancePin("1234".toCharArray())
        session.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        assertNull(session.nextAutoLockDelayMillis())

        session.unlockWithBiometricSuccess()
        assertEquals(timeoutMs, session.nextAutoLockDelayMillis())

        now += 90_000L
        assertEquals(timeoutMs - 90_000L, session.nextAutoLockDelayMillis())

        now += timeoutMs
        assertEquals(0L, session.nextAutoLockDelayMillis())

        session.lockSession()
        assertNull(session.nextAutoLockDelayMillis())
    }
}
