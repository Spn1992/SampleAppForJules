package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.feature.blocking.BlockingRepository
import com.mysmsapp.privatesms.feature.blocking.SystemBlocklistReconcileResult
import com.mysmsapp.privatesms.feature.onboarding.OnboardingSystemBlocklistImportResult
import com.mysmsapp.privatesms.feature.onboarding.OnboardingSystemBlocklistImporter
import com.mysmsapp.privatesms.feature.onboarding.OnboardingSystemBlocklistStatus
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production `:app` facade bridging `:feature:onboarding` Quick Setup's one-tap Android blocklist
 * import card to [BlockingRepository] without coupling `:feature:onboarding` to `:feature:blocking`.
 */
@Singleton
class AppOnboardingSystemBlocklistImporter
    @Inject
    constructor(
        private val blockingRepository: BlockingRepository,
    ) : OnboardingSystemBlocklistImporter {
        override suspend fun inspectImportableNumbers(): OnboardingSystemBlocklistStatus =
            runCatching {
                val (available, count) = blockingRepository.countImportableSystemBlockedNumbers()
                OnboardingSystemBlocklistStatus(
                    available = available,
                    importableCount = count,
                )
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                OnboardingSystemBlocklistStatus(available = false, importableCount = 0)
            }

        override suspend fun importSystemBlockedNumbers(): OnboardingSystemBlocklistImportResult =
            runCatching {
                when (val result = blockingRepository.reconcileSystemBlockedNumbers()) {
                    is SystemBlocklistReconcileResult.Success ->
                        OnboardingSystemBlocklistImportResult.Imported(result.importedCount)

                    is SystemBlocklistReconcileResult.Unavailable ->
                        OnboardingSystemBlocklistImportResult.Unavailable
                }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                OnboardingSystemBlocklistImportResult.Failed
            }
    }
