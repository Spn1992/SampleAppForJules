package com.mysmsapp.privatesms.feature.onboarding

import com.mysmsapp.privatesms.core.designsystem.component.UnlockChecklistPhase
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin

/**
 * Explicit onboarding state machine states (`Requirement 2`):
 * Explanation -> RoleTrigger -> AppInfoUnlock -> FinalGrant -> Notifications -> Completed.
 */
enum class OnboardingStep {
    EXPLANATION,
    ROLE_TRIGGER,
    APP_INFO_UNLOCK,
    FINAL_GRANT,
    NOTIFICATIONS,
    CONTACTS,
    COMPLETED,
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
    val statusAnnouncement: String? = null,
    val sortingState: InboxSortingState = InboxSortingState.BlockedUntilOnboardingComplete,
) {
    val stepLabel: String
        get() {
            if (step == OnboardingStep.CONTACTS) {
                return "Optional · Contacts"
            }
            val totalSteps = if (installSource.isRestrictedSettingsGuarded) GUARDED_TOTAL_STEPS else STANDARD_TOTAL_STEPS
            val currentStep =
                when (step) {
                    OnboardingStep.EXPLANATION,
                    OnboardingStep.ROLE_TRIGGER,
                    -> FIRST_STEP

                    OnboardingStep.APP_INFO_UNLOCK,
                    OnboardingStep.FINAL_GRANT,
                    -> SECOND_STEP

                    OnboardingStep.NOTIFICATIONS,
                    OnboardingStep.CONTACTS,
                    OnboardingStep.COMPLETED,
                    -> totalSteps
                }
            return "Step $currentStep of $totalSteps"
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
        const val STANDARD_TOTAL_STEPS = 2
        const val GUARDED_TOTAL_STEPS = 3
    }
}

sealed interface OnboardingEffect {
    data object LaunchSmsRoleRequest : OnboardingEffect

    data object OpenAppInfoSettings : OnboardingEffect

    data object RequestNotificationsPermission : OnboardingEffect

    data object RequestContactsPermission : OnboardingEffect

    data object NavigateToInbox : OnboardingEffect
}
