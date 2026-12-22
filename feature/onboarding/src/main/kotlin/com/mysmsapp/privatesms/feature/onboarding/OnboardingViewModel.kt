package com.mysmsapp.privatesms.feature.onboarding

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
@Suppress("TooManyFunctions", "LongParameterList")
class OnboardingViewModel private constructor(
    private val installSourceDetector: InstallSourceDetector,
    private val smsRoleController: SmsRoleController,
    private val onboardingStateStore: OnboardingStateStore,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val contactsResolver: ContactsResolver?,
    private val telephonySyncReconcilerProvider: (() -> TelephonySyncReconciler?)?,
    private val quickSetupPreferencesStore: OnboardingQuickSetupPreferencesStore,
) : ViewModel() {
    @Inject
    constructor(
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        onboardingStateStore: OnboardingStateStore,
        backgroundInboxSorter: BackgroundInboxSorter,
        contactsResolver: ContactsResolver,
        telephonySyncReconciler: Lazy<TelephonySyncReconciler>,
        quickSetupPreferencesStore: OnboardingQuickSetupPreferencesStore,
    ) : this(
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        onboardingStateStore = onboardingStateStore,
        backgroundInboxSorter = backgroundInboxSorter,
        contactsResolver = contactsResolver,
        telephonySyncReconcilerProvider = { telephonySyncReconciler.get() },
        quickSetupPreferencesStore = quickSetupPreferencesStore,
    )

    constructor(
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        onboardingStateStore: OnboardingStateStore,
        backgroundInboxSorter: BackgroundInboxSorter,
        contactsResolver: ContactsResolver? = null,
        telephonySyncReconciler: TelephonySyncReconciler? = null,
        quickSetupPreferencesStore: OnboardingQuickSetupPreferencesStore = InMemoryOnboardingQuickSetupPreferencesStore(),
    ) : this(
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        onboardingStateStore = onboardingStateStore,
        backgroundInboxSorter = backgroundInboxSorter,
        contactsResolver = contactsResolver,
        telephonySyncReconcilerProvider = telephonySyncReconciler?.let { reconciler -> { reconciler } },
        quickSetupPreferencesStore = quickSetupPreferencesStore,
    )

    private val initialInstallSource = installSourceDetector.classifyInstallSource()
    private val initialOemSkin = installSourceDetector.detectOemSkin()
    private val initialRoleHeld = smsRoleController.isSmsRoleHeld()
    private val initialNotifGranted = smsRoleController.isNotificationsPermissionGranted()
    private val initialContactsGranted = contactsResolver?.hasReadContactsPermission() ?: true
    private var shouldRefreshContactTitlesOnCompletion: Boolean = false

    private val _uiState =
        MutableStateFlow(
            OnboardingUiState(
                appName = AppBrandConfig.DEFAULT_APP_NAME,
                step =
                    when {
                        onboardingStateStore.isOnboardingCompletedSync() -> OnboardingStep.COMPLETED
                        initialRoleHeld -> OnboardingStep.NOTIFICATIONS
                        else -> OnboardingStep.EXPLANATION
                    },
                installSource = initialInstallSource,
                selectedOemSkin = initialOemSkin,
                isOemGuideExpanded = initialOemSkin != OemSkin.PIXEL,
                isSmsRoleHeld = initialRoleHeld,
                isNotificationsGranted = initialNotifGranted,
                isContactsGranted = initialContactsGranted,
                includesContactsStep = contactsResolver != null && !initialContactsGranted,
                requiresRuntimeNotificationPrompt =
                    smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU && !initialNotifGranted,
                sortingState = backgroundInboxSorter.sortingState.value,
            ),
        )
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    private val _effects = Channel<OnboardingEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            backgroundInboxSorter.sortingState.collect { sortState ->
                _uiState.update { it.copy(sortingState = sortState) }
            }
        }
        viewModelScope.launch {
            quickSetupPreferencesStore.preferences.collect { prefs ->
                _uiState.update { current ->
                    if (current.hasUnsavedQuickSetupChanges) {
                        if (current.quickSetupBaseline == prefs) {
                            current
                        } else {
                            current.copy(quickSetupBaseline = prefs)
                        }
                    } else if (current.quickSetup == prefs && current.quickSetupBaseline == prefs) {
                        current
                    } else {
                        current.copy(
                            quickSetup = prefs,
                            quickSetupBaseline = prefs,
                        )
                    }
                }
            }
        }
    }

    /**
     * Triggered from the Explanation screen (`Requirement 3`): always launches
     * `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` BEFORE ever deep-linking
     * to App Info so Android records `ECM_STATE_GUARDED_AND_ACKNOWLEDGED`.
     */
    fun onRequestInitialSmsRoleClicked() {
        if (smsRoleController.isSmsRoleHeld()) {
            advanceAfterSmsRoleGranted()
            return
        }
        _uiState.update { current ->
            current.copy(
                step = OnboardingStep.ROLE_TRIGGER,
                hasTriggeredInitialRolePrompt = true,
                statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_opening_sms_prompt),
            )
        }
        _effects.trySend(OnboardingEffect.LaunchSmsRoleRequest)
    }

    /**
     * Handles return from `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` (`Requirement 4`).
     */
    fun onSmsRoleRequestResult() {
        val roleHeld = smsRoleController.isSmsRoleHeld()
        if (roleHeld) {
            advanceAfterSmsRoleGranted()
            return
        }

        val refreshedSource = installSourceDetector.classifyInstallSource()
        _uiState.update { current ->
            if (refreshedSource.isRestrictedSettingsGuarded) {
                val returnedFromFinalAttempt = current.step == OnboardingStep.FINAL_GRANT
                current.copy(
                    installSource = refreshedSource,
                    isSmsRoleHeld = false,
                    step = OnboardingStep.APP_INFO_UNLOCK,
                    awaitingReturnFromAppInfo = false,
                    statusAnnouncement =
                        if (returnedFromFinalAttempt) {
                            OnboardingUiText.Resource(R.string.onboarding_status_restricted_still_blocked)
                        } else {
                            OnboardingUiText.Resource(R.string.onboarding_status_first_prompt_blocked)
                        },
                )
            } else {
                current.copy(
                    installSource = refreshedSource,
                    isSmsRoleHeld = false,
                    step = OnboardingStep.EXPLANATION,
                    awaitingReturnFromAppInfo = false,
                    statusAnnouncement =
                        OnboardingUiText.Resource(
                            R.string.onboarding_status_default_sms_required,
                            listOf(current.appName),
                        ),
                )
            }
        }
    }

    /**
     * Deep-links to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` ONLY after the initial
     * `RoleManager.ROLE_SMS` prompt has been triggered (`Requirement 3` & `Requirement 5`).
     */
    fun onOpenAppInfoClicked() {
        val current = _uiState.value
        if (!current.hasTriggeredInitialRolePrompt) {
            onRequestInitialSmsRoleClicked()
            return
        }
        _uiState.update {
            it.copy(
                awaitingReturnFromAppInfo = true,
                statusAnnouncement =
                    OnboardingUiText.Resource(
                        R.string.onboarding_status_opening_app_info,
                        listOf(it.appName),
                    ),
            )
        }
        _effects.trySend(OnboardingEffect.OpenAppInfoSettings)
    }

    /**
     * Handles failure when launching `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`
     * (for example, `ActivityNotFoundException` or `SecurityException` on restricted OEM builds).
     */
    fun onOpenAppInfoFailed() {
        _uiState.update { current ->
            current.copy(
                awaitingReturnFromAppInfo = false,
                statusAnnouncement =
                    OnboardingUiText.Resource(
                        R.string.onboarding_status_open_app_info_failed,
                        listOf(current.appName),
                    ),
            )
        }
    }

    /**
     * Invoked by `LifecycleResumeEffect` whenever the onboarding screen returns to the foreground
     * (`Requirement 6`).
     */
    fun onForegroundResume() {
        val roleHeld = smsRoleController.isSmsRoleHeld()
        val notifGranted = smsRoleController.isNotificationsPermissionGranted()

        if (roleHeld) {
            val contactsGranted = contactsResolver?.hasReadContactsPermission() ?: true
            val currentStep = _uiState.value.step
            val isPostRoleStep =
                currentStep in
                    setOf(
                        OnboardingStep.NOTIFICATIONS,
                        OnboardingStep.CONTACTS,
                        OnboardingStep.BACKUP_RESTORE,
                        OnboardingStep.QUICK_SETUP,
                        OnboardingStep.COMPLETED,
                    )
            if (!isPostRoleStep) {
                advanceAfterSmsRoleGranted()
            } else {
                _uiState.update {
                    it.copy(
                        isSmsRoleHeld = true,
                        isNotificationsGranted = notifGranted,
                        isContactsGranted = contactsGranted,
                        requiresRuntimeNotificationPrompt =
                            smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU && !notifGranted,
                    )
                }
                if (currentStep == OnboardingStep.CONTACTS && contactsGranted) {
                    onContactsPermissionResult(true)
                }
            }
            return
        }

        val snapshot = _uiState.value
        if (snapshot.step == OnboardingStep.APP_INFO_UNLOCK && snapshot.awaitingReturnFromAppInfo) {
            _uiState.update {
                it.copy(
                    step = OnboardingStep.FINAL_GRANT,
                    awaitingReturnFromAppInfo = false,
                    statusAnnouncement =
                        OnboardingUiText.Resource(
                            R.string.onboarding_status_welcome_back_confirm,
                            listOf(it.appName),
                        ),
                )
            }
            _effects.trySend(OnboardingEffect.LaunchSmsRoleRequest)
        }
    }

    /**
     * Manual one-tap retry button ("I enabled it, try again") if the user enabled restricted
     * settings via Recents or returned early (`Requirement 6` & `Constraint 5`).
     */
    fun onManualRetryRoleClicked() {
        if (smsRoleController.isSmsRoleHeld()) {
            advanceAfterSmsRoleGranted()
            return
        }
        _uiState.update {
            it.copy(
                step = OnboardingStep.FINAL_GRANT,
                awaitingReturnFromAppInfo = false,
                statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_checking_sms_permission),
            )
        }
        _effects.trySend(OnboardingEffect.LaunchSmsRoleRequest)
    }

    fun onToggleOemGuide() {
        _uiState.update { it.copy(isOemGuideExpanded = !it.isOemGuideExpanded) }
    }

    fun onSelectOemSkin(skin: OemSkin) {
        _uiState.update {
            it.copy(
                selectedOemSkin = skin,
                isOemGuideExpanded = true,
            )
        }
    }

    fun onBackFromUnlockClicked() {
        _uiState.update {
            it.copy(
                step = OnboardingStep.EXPLANATION,
                awaitingReturnFromAppInfo = false,
                statusAnnouncement = null,
            )
        }
    }

    fun onPrimaryNotificationsActionClicked() {
        val notifGranted = smsRoleController.isNotificationsPermissionGranted()
        if (smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU && !notifGranted) {
            _effects.trySend(OnboardingEffect.RequestNotificationsPermission)
        } else {
            advanceAfterNotificationsStep()
        }
    }

    fun onNotificationsPermissionResult(granted: Boolean) {
        _uiState.update {
            it.copy(
                isNotificationsGranted = granted,
                requiresRuntimeNotificationPrompt = false,
            )
        }
        advanceAfterNotificationsStep()
    }

    fun onSkipNotificationsClicked() {
        advanceAfterNotificationsStep()
    }

    fun onPrimaryContactsActionClicked() {
        val resolver = contactsResolver
        if (resolver == null || resolver.hasReadContactsPermission()) {
            onContactsPermissionResult(true)
        } else {
            _effects.trySend(OnboardingEffect.RequestContactsPermission)
        }
    }

    fun onContactsPermissionResult(granted: Boolean) {
        val effectiveGranted = granted || (contactsResolver?.hasReadContactsPermission() == true)
        _uiState.update { it.copy(isContactsGranted = effectiveGranted) }
        if (effectiveGranted) {
            contactsResolver?.clearCache()
        }
        advanceToBackupRestoreStep(refreshContactTitles = effectiveGranted)
    }

    fun onSkipContactsClicked() {
        advanceToBackupRestoreStep(refreshContactTitles = false)
    }

    fun onBackFromContactsClicked() {
        _uiState.update {
            it.copy(
                step = OnboardingStep.NOTIFICATIONS,
                statusAnnouncement = null,
            )
        }
    }

    fun onPrimaryBackupRestoreActionClicked() {
        _effects.trySend(OnboardingEffect.OpenBackupRestore)
    }

    fun onSkipBackupRestoreClicked() {
        advanceToQuickSetupStep()
    }

    fun onBackFromBackupRestoreClicked() {
        val current = _uiState.value
        val previousStep =
            if (current.includesContactsStep && !current.isContactsGranted) {
                OnboardingStep.CONTACTS
            } else {
                OnboardingStep.NOTIFICATIONS
            }
        _uiState.update {
            it.copy(
                step = previousStep,
                statusAnnouncement = null,
            )
        }
    }

    fun onSkipToInboxClicked() {
        val shouldRefresh =
            shouldRefreshContactTitlesOnCompletion || (contactsResolver?.hasReadContactsPermission() == true)
        completeOnboardingAndStartInboxSorting(refreshContactTitles = shouldRefresh)
    }

    fun onBackupRestoreCompleted() {
        advanceToQuickSetupStep()
    }

    fun onBackFromQuickSetupClicked() {
        _uiState.update {
            it.copy(
                step = OnboardingStep.BACKUP_RESTORE,
                statusAnnouncement = null,
            )
        }
    }

    fun onFinishQuickSetupClicked() {
        val snapshot = _uiState.value
        val pendingPreferences = snapshot.quickSetup
        val baselinePreferences = snapshot.quickSetupBaseline
        completeOnboardingAndStartInboxSorting(
            refreshContactTitles = shouldRefreshContactTitlesOnCompletion,
            beforeComplete = {
                persistQuickSetupChanges(
                    baseline = baselinePreferences,
                    updated = pendingPreferences,
                )
                _uiState.update { current ->
                    current.copy(quickSetupBaseline = pendingPreferences)
                }
            },
        )
    }

    fun onSkipQuickSetupClicked() {
        _uiState.update { current ->
            if (current.hasUnsavedQuickSetupChanges) {
                current.copy(quickSetup = current.quickSetupBaseline)
            } else {
                current
            }
        }
        completeOnboardingAndStartInboxSorting(refreshContactTitles = shouldRefreshContactTitlesOnCompletion)
    }

    fun onSelectThemePreference(preference: ThemePreference) {
        _uiState.update { current ->
            current.copy(quickSetup = current.quickSetup.copy(themePreference = preference))
        }
    }

    fun onSelectDefaultInboxTab(tab: InboxFilterTab) {
        _uiState.update { current ->
            current.copy(quickSetup = current.quickSetup.copy(defaultInboxTab = tab))
        }
    }

    fun onSelectOtpRetentionWindow(window: OtpRetentionWindow) {
        _uiState.update { current ->
            current.copy(quickSetup = current.quickSetup.copy(otpRetentionWindow = window))
        }
    }

    fun onToggleHideNotificationPreviews(enabled: Boolean) {
        _uiState.update { current ->
            current.copy(quickSetup = current.quickSetup.copy(hideNotificationPreviews = enabled))
        }
    }

    fun onToggleWholeAppFlagSecure(enabled: Boolean) {
        _uiState.update { current ->
            current.copy(quickSetup = current.quickSetup.copy(wholeAppFlagSecureEnabled = enabled))
        }
    }

    fun onToggleHidePassbookBalances(enabled: Boolean) {
        _uiState.update { current ->
            current.copy(quickSetup = current.quickSetup.copy(hidePassbookBalances = enabled))
        }
    }

    private fun advanceToQuickSetupStep() {
        _uiState.update {
            it.copy(
                step = OnboardingStep.QUICK_SETUP,
                statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_optional_quick_setup),
            )
        }
    }

    private fun advanceAfterNotificationsStep() {
        val resolver = contactsResolver
        if (resolver != null && !resolver.hasReadContactsPermission()) {
            _uiState.update {
                it.copy(
                    step = OnboardingStep.CONTACTS,
                    isContactsGranted = false,
                    statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_optional_contacts),
                )
            }
        } else {
            advanceToBackupRestoreStep(refreshContactTitles = resolver != null)
        }
    }

    private fun advanceToBackupRestoreStep(refreshContactTitles: Boolean) {
        shouldRefreshContactTitlesOnCompletion = refreshContactTitles
        _uiState.update {
            it.copy(
                step = OnboardingStep.BACKUP_RESTORE,
                statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_optional_restore),
            )
        }
    }

    private fun advanceAfterSmsRoleGranted() {
        val notifGranted = smsRoleController.isNotificationsPermissionGranted()
        _uiState.update {
            it.copy(
                isSmsRoleHeld = true,
                isNotificationsGranted = notifGranted,
                requiresRuntimeNotificationPrompt =
                    smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU && !notifGranted,
                step = OnboardingStep.NOTIFICATIONS,
                awaitingReturnFromAppInfo = false,
                statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_sms_access_granted),
            )
        }
    }

    private suspend fun persistQuickSetupChanges(
        baseline: OnboardingQuickSetupPreferences,
        updated: OnboardingQuickSetupPreferences,
    ) {
        if (updated.themePreference != baseline.themePreference) {
            quickSetupPreferencesStore.setThemePreference(updated.themePreference)
        }
        if (updated.defaultInboxTab != baseline.defaultInboxTab) {
            quickSetupPreferencesStore.setDefaultInboxTab(updated.defaultInboxTab)
        }
        if (updated.otpRetentionWindow != baseline.otpRetentionWindow) {
            quickSetupPreferencesStore.setOtpRetentionWindow(updated.otpRetentionWindow)
        }
        if (updated.hideNotificationPreviews != baseline.hideNotificationPreviews) {
            quickSetupPreferencesStore.setHideNotificationPreviews(updated.hideNotificationPreviews)
        }
        if (updated.wholeAppFlagSecureEnabled != baseline.wholeAppFlagSecureEnabled) {
            quickSetupPreferencesStore.setWholeAppFlagSecureEnabled(updated.wholeAppFlagSecureEnabled)
        }
        if (updated.hidePassbookBalances != baseline.hidePassbookBalances) {
            quickSetupPreferencesStore.setHidePassbookBalances(updated.hidePassbookBalances)
        }
    }

    private fun completeOnboardingAndStartInboxSorting(
        refreshContactTitles: Boolean = false,
        beforeComplete: (suspend () -> Unit)? = null,
    ) {
        if (!smsRoleController.isSmsRoleHeld()) {
            onSmsRoleRequestResult()
            return
        }
        viewModelScope.launch {
            beforeComplete?.invoke()
            onboardingStateStore.markOnboardingCompleted()
            backgroundInboxSorter.startInitialSortIfAuthorized()
            if (refreshContactTitles) {
                runCatching {
                    telephonySyncReconcilerProvider?.invoke()?.refreshContactDisplayTitlesIfNeeded(force = true)
                }
            }
            _uiState.update {
                it.copy(
                    step = OnboardingStep.COMPLETED,
                    isSmsRoleHeld = true,
                    sortingState = backgroundInboxSorter.sortingState.value,
                    statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_setup_complete),
                )
            }
            _effects.trySend(OnboardingEffect.NavigateToInbox)
        }
    }

    fun buildRequestSmsRoleIntent() = smsRoleController.createRequestSmsRoleIntent()

    fun buildAppInfoSettingsIntent() = smsRoleController.createAppInfoSettingsIntent()
}
