package com.mysmsapp.privatesms.feature.onboarding

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.designsystem.component.UnlockChecklistPhase
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin

/**
 * Locale-aware UI text model for `:feature:onboarding` so ViewModels and state models
 * emit typed string resources instead of hardcoded English strings.
 */
sealed interface OnboardingUiText {
    data class Resource(
        @StringRes val resId: Int,
        val formatArgs: List<Any> = emptyList(),
    ) : OnboardingUiText

    data class PluralResource(
        @PluralsRes val resId: Int,
        val quantity: Int,
    ) : OnboardingUiText

    data class Plain(
        val text: String,
    ) : OnboardingUiText

    fun resolve(context: Context): String =
        when (this) {
            is Plain -> text
            is Resource ->
                if (formatArgs.isEmpty()) {
                    context.getString(resId)
                } else {
                    context.getString(resId, *formatArgs.toTypedArray())
                }

            is PluralResource -> context.resources.getQuantityString(resId, quantity, quantity)
        }
}

/**
 * Explicit onboarding state machine states (`Requirement 2`):
 * Explanation -> RoleTrigger -> AppInfoUnlock -> FinalGrant -> Notifications -> Contacts ->
 * BackupRestore -> QuickSetup -> Completed.
 */
enum class OnboardingStep {
    EXPLANATION,
    ROLE_TRIGGER,
    APP_INFO_UNLOCK,
    FINAL_GRANT,
    NOTIFICATIONS,
    CONTACTS,
    BACKUP_RESTORE,
    QUICK_SETUP,
    COMPLETED,
}

data class OnboardingSystemBlocklistImportState(
    val importableCount: Int = 0,
    val isImporting: Boolean = false,
    val importedCount: Int? = null,
    val isDismissed: Boolean = false,
    val isUnavailable: Boolean = false,
) {
    val shouldShowCard: Boolean
        get() = !isDismissed && (importableCount > 0 || (importedCount != null && importedCount > 0))
}

data class OnboardingUiState(
    val appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    val step: OnboardingStep = OnboardingStep.EXPLANATION,
    val installSource: InstallSourceClassification,
    val selectedOemSkin: OemSkin = OemSkin.PIXEL,
    val isOemGuideExpanded: Boolean = false,
    val isSmsRoleHeld: Boolean = false,
    val isNotificationsGranted: Boolean = false,
    val isContactsGranted: Boolean = false,
    val requiresRuntimeNotificationPrompt: Boolean = false,
    val hasTriggeredInitialRolePrompt: Boolean = false,
    val awaitingReturnFromAppInfo: Boolean = false,
    val statusAnnouncement: OnboardingUiText? = null,
    val sortingState: InboxSortingState = InboxSortingState.BlockedUntilOnboardingComplete,
    val cloudBackupEnabled: Boolean = false,
    val includesContactsStep: Boolean = !isContactsGranted,
    val quickSetup: OnboardingQuickSetupPreferences = OnboardingQuickSetupPreferences(),
    val quickSetupBaseline: OnboardingQuickSetupPreferences = quickSetup,
    val systemBlocklistImport: OnboardingSystemBlocklistImportState = OnboardingSystemBlocklistImportState(),
) {
    val hasUnsavedQuickSetupChanges: Boolean
        get() = quickSetup != quickSetupBaseline

    val hasContactsStep: Boolean
        get() = includesContactsStep || step == OnboardingStep.CONTACTS

    val totalSteps: Int
        get() {
            val baseSteps =
                if (installSource.isRestrictedSettingsGuarded) {
                    GUARDED_BASE_STEPS
                } else {
                    STANDARD_BASE_STEPS
                }
            return baseSteps + if (hasContactsStep) 1 else 0
        }

    val stepNumber: Int
        get() {
            val notificationsStep =
                if (installSource.isRestrictedSettingsGuarded) {
                    THIRD_STEP
                } else {
                    SECOND_STEP
                }
            return when (step) {
                OnboardingStep.EXPLANATION,
                OnboardingStep.ROLE_TRIGGER,
                -> FIRST_STEP

                OnboardingStep.APP_INFO_UNLOCK,
                OnboardingStep.FINAL_GRANT,
                -> SECOND_STEP

                OnboardingStep.NOTIFICATIONS -> notificationsStep

                OnboardingStep.CONTACTS -> notificationsStep + 1

                OnboardingStep.BACKUP_RESTORE -> totalSteps - 1

                OnboardingStep.QUICK_SETUP,
                OnboardingStep.COMPLETED,
                -> totalSteps
            }
        }

    val stepLabel: OnboardingUiText
        get() =
            when (step) {
                OnboardingStep.CONTACTS,
                OnboardingStep.BACKUP_RESTORE,
                OnboardingStep.QUICK_SETUP,
                ->
                    OnboardingUiText.Resource(
                        R.string.onboarding_step_optional_label_format,
                        listOf(stepNumber, totalSteps),
                    )

                else -> OnboardingUiText.Resource(R.string.onboarding_step_label_format, listOf(stepNumber, totalSteps))
            }

    val unlockChecklistPhase: UnlockChecklistPhase
        get() =
            when (step) {
                OnboardingStep.FINAL_GRANT -> UnlockChecklistPhase.SET_DEFAULT_SMS_ROLE
                else -> UnlockChecklistPhase.ALLOW_RESTRICTED_SETTINGS
            }

    private companion object {
        const val FIRST_STEP = 1
        const val SECOND_STEP = 2
        const val THIRD_STEP = 3
        const val STANDARD_BASE_STEPS = 4
        const val GUARDED_BASE_STEPS = 5
    }
}

sealed interface OnboardingEffect {
    data object LaunchSmsRoleRequest : OnboardingEffect

    data object OpenAppInfoSettings : OnboardingEffect

    data object RequestNotificationsPermission : OnboardingEffect

    data object RequestContactsPermission : OnboardingEffect

    data object OpenBackupRestore : OnboardingEffect

    data object NavigateToInbox : OnboardingEffect
}
