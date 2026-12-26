package com.mysmsapp.privatesms.feature.onboarding

data class OnboardingSystemBlocklistStatus(
    val available: Boolean = false,
    val importableCount: Int = 0,
)

sealed interface OnboardingSystemBlocklistImportResult {
    data class Imported(
        val importedCount: Int,
    ) : OnboardingSystemBlocklistImportResult

    data object Unavailable : OnboardingSystemBlocklistImportResult

    data object Failed : OnboardingSystemBlocklistImportResult
}

/**
 * Decoupled bridge allowing `:feature:onboarding` to inspect and import Android's system
 * blocked numbers into local sender rules without coupling `:feature:onboarding` to
 * `:feature:blocking` or `:core:database`.
 *
 * The production implementation is bound in `:app` via Hilt.
 */
interface OnboardingSystemBlocklistImporter {
    suspend fun inspectImportableNumbers(): OnboardingSystemBlocklistStatus

    suspend fun importSystemBlockedNumbers(): OnboardingSystemBlocklistImportResult
}

object NoOpOnboardingSystemBlocklistImporter : OnboardingSystemBlocklistImporter {
    override suspend fun inspectImportableNumbers(): OnboardingSystemBlocklistStatus =
        OnboardingSystemBlocklistStatus(available = false, importableCount = 0)

    override suspend fun importSystemBlockedNumbers(): OnboardingSystemBlocklistImportResult =
        OnboardingSystemBlocklistImportResult.Unavailable
}
