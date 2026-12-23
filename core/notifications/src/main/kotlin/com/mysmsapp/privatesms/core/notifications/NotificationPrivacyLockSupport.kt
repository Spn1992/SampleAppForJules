package com.mysmsapp.privatesms.core.notifications

import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager

/**
 * Shared fail-closed privacy lock evaluator for notification helpers and dispatchers.
 *
 * Returns `false` when no session manager provider is supplied or when the resolved manager is
 * unlocked, and fails closed (`true`) whenever provider resolution or lock evaluation throws.
 */
object NotificationPrivacyLockSupport {
    fun isWholeAppLocked(provider: (() -> VaultAuthSessionManager?)?): Boolean {
        if (provider == null) return false
        return runCatching { provider.invoke()?.isWholeAppLocked() == true }
            .getOrElse { true }
    }

    fun isFinanceLocked(provider: (() -> FinanceAuthSessionManager?)?): Boolean {
        if (provider == null) return false
        return runCatching { provider.invoke()?.isFinanceLocked() == true }
            .getOrElse { true }
    }
}
