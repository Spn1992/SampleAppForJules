package com.mysmsapp.privatesms.core.notifications

import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.CancellationException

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

    suspend fun resolveHideBalancesDefaultFailClosed(provider: (() -> PassbookPrivacyPreferencesStore?)?): Boolean {
        if (provider == null) return false
        return try {
            provider.invoke()?.isHideBalancesDefaultEnabled() == true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            true
        }
    }

    suspend fun shouldRedactFinancialAlertDetails(
        vaultAuthSessionManagerProvider: (() -> VaultAuthSessionManager?)?,
        financeAuthSessionManagerProvider: (() -> FinanceAuthSessionManager?)?,
        previewPreferencesStoreProvider: (() -> NotificationPreviewPreferencesStore?)?,
        passbookPrivacyPreferencesStoreProvider: (() -> PassbookPrivacyPreferencesStore?)? = null,
    ): Boolean {
        if (isWholeAppLocked(vaultAuthSessionManagerProvider)) return true
        if (isFinanceLocked(financeAuthSessionManagerProvider)) return true
        if (resolveHideBalancesDefaultFailClosed(passbookPrivacyPreferencesStoreProvider)) return true
        val previewMode =
            NotificationPreviewPrivacyModeResolver.resolveSuspendFailClosed(
                provider = previewPreferencesStoreProvider,
                stores = null,
            )
        return previewMode.redactsNonMessageAlertDetails
    }
}
