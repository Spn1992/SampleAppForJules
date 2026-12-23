package com.mysmsapp.privatesms.core.notifications

import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FinancePinKeyPolicy
import com.mysmsapp.privatesms.core.security.FinancePinRecord
import com.mysmsapp.privatesms.core.security.FinancePinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class NotificationPrivacyLockSupportTest {
    @Test
    fun `isWholeAppLocked returns false when provider is null or returns null`() {
        assertFalse(NotificationPrivacyLockSupport.isWholeAppLocked(null))
        assertFalse(NotificationPrivacyLockSupport.isWholeAppLocked { null })
    }

    @Test
    fun `isWholeAppLocked reflects unlocked and locked VaultAuthSessionManager states`() {
        val unlockedManager =
            VaultAuthSessionManager().apply {
                setAppLockEnabled(false)
            }
        val lockedManager =
            VaultAuthSessionManager().apply {
                setAppLockEnabled(true)
                lockSession()
            }

        assertFalse(NotificationPrivacyLockSupport.isWholeAppLocked { unlockedManager })
        assertTrue(NotificationPrivacyLockSupport.isWholeAppLocked { lockedManager })
    }

    @Test
    fun `isWholeAppLocked fails closed when provider throws or storage read errors`() {
        assertTrue(
            NotificationPrivacyLockSupport.isWholeAppLocked {
                error("Simulated DI provider failure")
            },
        )

        val failingStore =
            object : VaultPinStore {
                override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                override fun read(): VaultPinRecord = throw IOException("Simulated read error")

                override fun write(record: VaultPinRecord) = Unit

                override fun clear() = Unit
            }
        val readErrorManager = VaultAuthSessionManager(pinStore = failingStore, pbkdf2Iterations = 10_000)
        assertTrue(NotificationPrivacyLockSupport.isWholeAppLocked { readErrorManager })
    }

    @Test
    fun `isFinanceLocked returns false when provider is null or returns null`() {
        assertFalse(NotificationPrivacyLockSupport.isFinanceLocked(null))
        assertFalse(NotificationPrivacyLockSupport.isFinanceLocked { null })
    }

    @Test
    fun `isFinanceLocked reflects unlocked and locked FinanceAuthSessionManager states`() {
        val unlockedManager =
            FinanceAuthSessionManager().apply {
                setFinanceLockEnabled(false)
            }
        val lockedManager =
            FinanceAuthSessionManager().apply {
                setFinanceLockEnabled(true)
                lockSession()
            }

        assertFalse(NotificationPrivacyLockSupport.isFinanceLocked { unlockedManager })
        assertTrue(NotificationPrivacyLockSupport.isFinanceLocked { lockedManager })
    }

    @Test
    fun `isFinanceLocked fails closed when provider throws or storage read errors`() {
        assertTrue(
            NotificationPrivacyLockSupport.isFinanceLocked {
                error("Simulated DI provider failure")
            },
        )

        val failingStore =
            object : FinancePinStore {
                override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                override fun read(): FinancePinRecord = throw IOException("Simulated read error")

                override fun write(record: FinancePinRecord) = Unit

                override fun clear() = Unit
            }
        val readErrorManager = FinanceAuthSessionManager(pinStore = failingStore, pbkdf2Iterations = 10_000)
        assertTrue(NotificationPrivacyLockSupport.isFinanceLocked { readErrorManager })
    }
}
