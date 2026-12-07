package com.mysmsapp.privatesms.feature.onboarding

import com.mysmsapp.privatesms.core.designsystem.component.UnlockChecklistPhase
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.SmsPersistenceCapability

/**
 * Explicit onboarding state machine states (`Requirement 2`):
 * Explanation -> RoleTrigger -> AppInfoUnlock -> FinalGrant -> Notifications -> Completed.
 */
enum class OnboardingStep(val stepNumber: Int, val totalSteps: Int = 7) {
    EXPLANATION(stepNumber = 3),
    ROLE_TRIGGER(stepNumber = 4),
    APP_INFO_UNLOCK(stepNumber = 4),
    FINAL_GRANT(stepNumber = 4),
    NOTIFICATIONS(stepNumber = 5),
    COMPLETED(stepNumber = 7),
    ;

    val stepLabel: String
        get() = "Step $stepNumber of $totalSteps"
}

data class OnboardingUiState(
    val appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    val step: OnboardingStep = OnboardingStep.EXPLANATION,
    val installSource: InstallSourceClassification,
    val selectedOemSkin: OemSkin = OemSkin.PIXEL,
    val isOemGuideExpanded: Boolean = false,
    val isSmsPersistenceEnabled: Boolean = SmsPersistenceCapability.IS_ENABLED,
    val isSmsRoleHeld: Boolean = false,
    val isNotificationsGranted: Boolean = false,
    val requiresRuntimeNotificationPrompt: Boolean = false,
    val hasTriggeredInitialRolePrompt: Boolean = false,
    val awaitingReturnFromAppInfo: Boolean = false,
    val statusAnnouncement: String? = null,
    val sortingState: InboxSortingState = InboxSortingState.BlockedUntilOnboardingComplete,
) {
    val unlockChecklistPhase: UnlockChecklistPhase
        get() = when (step) {
            OnboardingStep.FINAL_GRANT -> UnlockChecklistPhase.SET_DEFAULT_SMS_ROLE
            else -> UnlockChecklistPhase.ALLOW_RESTRICTED_SETTINGS
        }
}

sealed interface OnboardingEffect {
    data object LaunchSmsRoleRequest : OnboardingEffect
    data object OpenAppInfoSettings : OnboardingEffect
    data object OpenDefaultAppsSettings : OnboardingEffect
    data object OpenSettingsScreen : OnboardingEffect
    data object RequestNotificationsPermission : OnboardingEffect
    data object NavigateToInbox : OnboardingEffect
}
