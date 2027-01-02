package com.mysmsapp.privatesms.feature.onboarding

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.PackageSourceKind
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

private data class InitialPlatformSnapshot(
    val installSource: InstallSourceClassification,
    val oemSkin: OemSkin,
    val roleHeld: Boolean,
    val notifGranted: Boolean,
    val contactsGranted: Boolean,
)

private data class ForegroundResumeSnapshot(
    val roleHeld: Boolean,
    val notifGranted: Boolean,
    val contactsGranted: Boolean,
)

private data class RoleResultSnapshot(
    val roleHeld: Boolean,
    val notifGranted: Boolean,
    val installSource: InstallSourceClassification?,
)

@HiltViewModel
@Suppress("TooManyFunctions", "LongParameterList", "LargeClass")
class OnboardingViewModel private constructor(
    private val installSourceDetector: InstallSourceDetector,
    private val smsRoleController: SmsRoleController,
    private val onboardingStateStore: OnboardingStateStore,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val contactsResolver: ContactsResolver?,
    private val telephonySyncReconcilerProvider: (() -> TelephonySyncReconciler?)?,
    private val quickSetupPreferencesStore: OnboardingQuickSetupPreferencesStore,
    private val systemBlocklistImporter: OnboardingSystemBlocklistImporter,
    private val ioDispatcher: CoroutineDispatcher,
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
        systemBlocklistImporter: OnboardingSystemBlocklistImporter,
        dispatcherProvider: DispatcherProvider,
    ) : this(
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        onboardingStateStore = onboardingStateStore,
        backgroundInboxSorter = backgroundInboxSorter,
        contactsResolver = contactsResolver,
        telephonySyncReconcilerProvider = { telephonySyncReconciler.get() },
        quickSetupPreferencesStore = quickSetupPreferencesStore,
        systemBlocklistImporter = systemBlocklistImporter,
        ioDispatcher = dispatcherProvider.io,
    )

    constructor(
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        onboardingStateStore: OnboardingStateStore,
        backgroundInboxSorter: BackgroundInboxSorter,
        contactsResolver: ContactsResolver? = null,
        telephonySyncReconciler: TelephonySyncReconciler? = null,
        quickSetupPreferencesStore: OnboardingQuickSetupPreferencesStore = InMemoryOnboardingQuickSetupPreferencesStore(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        systemBlocklistImporter: OnboardingSystemBlocklistImporter = NoOpOnboardingSystemBlocklistImporter,
    ) : this(
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        onboardingStateStore = onboardingStateStore,
        backgroundInboxSorter = backgroundInboxSorter,
        contactsResolver = contactsResolver,
        telephonySyncReconcilerProvider = telephonySyncReconciler?.let { reconciler -> { reconciler } },
        quickSetupPreferencesStore = quickSetupPreferencesStore,
        systemBlocklistImporter = systemBlocklistImporter,
        ioDispatcher = ioDispatcher,
    )

    private var shouldRefreshContactTitlesOnCompletion: Boolean = false
    private var hasUserInteractedWithOemGuide: Boolean = false
    private var foregroundResumeJob: Job? = null

    private val _uiState =
        MutableStateFlow(
            OnboardingUiState(
                appName = AppBrandConfig.DEFAULT_APP_NAME,
                step =
                    if (onboardingStateStore.isOnboardingCompletedSync()) {
                        OnboardingStep.COMPLETED
                    } else {
                        OnboardingStep.EXPLANATION
                    },
                installSource =
                    InstallSourceClassification(
                        sdkInt = smsRoleController.sdkInt,
                        sourceKind = PackageSourceKind.UNSPECIFIED,
                        rawPackageSource = PackageSourceKind.UNSPECIFIED.code,
                    ),
                selectedOemSkin = OemSkin.PIXEL,
                isOemGuideExpanded = false,
                isSmsRoleHeld = false,
                isNotificationsGranted = false,
                isContactsGranted = contactsResolver == null,
                includesContactsStep = false,
                requiresRuntimeNotificationPrompt =
                    smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU,
                sortingState = backgroundInboxSorter.sortingState.value,
            ),
        )
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    private val _effects = Channel<OnboardingEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        hydrateInitialPlatformState()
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

    private fun hydrateInitialPlatformState() {
        viewModelScope.launch {
            val snapshot =
                withContext(ioDispatcher) {
                    InitialPlatformSnapshot(
                        installSource = installSourceDetector.classifyInstallSource(),
                        oemSkin = installSourceDetector.detectOemSkin(),
                        roleHeld = smsRoleController.isSmsRoleHeld(),
                        notifGranted = smsRoleController.isNotificationsPermissionGranted(),
                        contactsGranted = contactsResolver?.hasReadContactsPermission() ?: true,
                    )
                }
            val isCompleted = onboardingStateStore.isOnboardingCompletedSync()
            _uiState.update { current ->
                val resolvedStep =
                    when {
                        isCompleted -> OnboardingStep.COMPLETED
                        current.step == OnboardingStep.EXPLANATION &&
                            !current.hasTriggeredInitialRolePrompt &&
                            snapshot.roleHeld -> OnboardingStep.NOTIFICATIONS
                        else -> current.step
                    }
                current.copy(
                    step = resolvedStep,
                    installSource = snapshot.installSource,
                    selectedOemSkin = if (hasUserInteractedWithOemGuide) current.selectedOemSkin else snapshot.oemSkin,
                    isOemGuideExpanded =
                        if (hasUserInteractedWithOemGuide) {
                            current.isOemGuideExpanded
                        } else {
                            snapshot.oemSkin != OemSkin.PIXEL
                        },
                    isSmsRoleHeld = snapshot.roleHeld || current.isSmsRoleHeld,
                    isNotificationsGranted = snapshot.notifGranted,
                    isContactsGranted = snapshot.contactsGranted,
                    includesContactsStep = contactsResolver != null && !snapshot.contactsGranted,
                    requiresRuntimeNotificationPrompt =
                        smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU && !snapshot.notifGranted,
                )
            }
        }
    }

    /**
     * Triggered from the Explanation screen (`Requirement 3`): always launches
     * `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` BEFORE ever deep-linking
     * to App Info so Android records `ECM_STATE_GUARDED_AND_ACKNOWLEDGED`.
     */
    fun onRequestInitialSmsRoleClicked() {
        foregroundResumeJob?.cancel()
        viewModelScope.launch {
            val (roleHeld, notifGranted) =
                withContext(ioDispatcher) {
                    val held = smsRoleController.isSmsRoleHeld()
                    held to if (held) smsRoleController.isNotificationsPermissionGranted() else false
                }
            if (roleHeld) {
                advanceAfterSmsRoleGranted(notifGranted)
                return@launch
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
    }

    /**
     * Handles return from `RoleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)` (`Requirement 4`).
     */
    fun onSmsRoleRequestResult() {
        foregroundResumeJob?.cancel()
        viewModelScope.launch {
            handleSmsRoleRequestResultSuspend()
        }
    }

    private suspend fun handleSmsRoleRequestResultSuspend() {
        val result =
            withContext(ioDispatcher) {
                val roleHeld = smsRoleController.isSmsRoleHeld()
                if (roleHeld) {
                    RoleResultSnapshot(
                        roleHeld = true,
                        notifGranted = smsRoleController.isNotificationsPermissionGranted(),
                        installSource = null,
                    )
                } else {
                    RoleResultSnapshot(
                        roleHeld = false,
                        notifGranted = false,
                        installSource = installSourceDetector.classifyInstallSource(),
                    )
                }
            }
        if (result.roleHeld) {
            advanceAfterSmsRoleGranted(result.notifGranted)
            return
        }

        val refreshedSource = requireNotNull(result.installSource)
        _uiState.update { current -> current.applySmsRoleDenied(refreshedSource) }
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
        foregroundResumeJob?.cancel()
        foregroundResumeJob =
            viewModelScope.launch {
                val resumeSnapshot =
                    withContext(ioDispatcher) {
                        val roleHeld = smsRoleController.isSmsRoleHeld()
                        val notifGranted = smsRoleController.isNotificationsPermissionGranted()
                        val contactsGranted =
                            if (roleHeld) {
                                contactsResolver?.hasReadContactsPermission() ?: true
                            } else {
                                false
                            }
                        ForegroundResumeSnapshot(
                            roleHeld = roleHeld,
                            notifGranted = notifGranted,
                            contactsGranted = contactsGranted,
                        )
                    }
                applyForegroundResumeSnapshot(resumeSnapshot)
            }
    }

    private fun applyForegroundResumeSnapshot(resumeSnapshot: ForegroundResumeSnapshot) {
        if (resumeSnapshot.roleHeld) {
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
                advanceAfterSmsRoleGranted(resumeSnapshot.notifGranted)
            } else {
                _uiState.update {
                    it.copy(
                        isSmsRoleHeld = true,
                        isNotificationsGranted = resumeSnapshot.notifGranted,
                        isContactsGranted = resumeSnapshot.contactsGranted,
                        requiresRuntimeNotificationPrompt =
                            smsRoleController.sdkInt >= Build.VERSION_CODES.TIRAMISU &&
                                !resumeSnapshot.notifGranted,
                    )
                }
                if (currentStep == OnboardingStep.CONTACTS && resumeSnapshot.contactsGranted) {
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
        foregroundResumeJob?.cancel()
        viewModelScope.launch {
            val (roleHeld, notifGranted) =
                withContext(ioDispatcher) {
                    val held = smsRoleController.isSmsRoleHeld()
                    held to if (held) smsRoleController.isNotificationsPermissionGranted() else false
                }
            if (roleHeld) {
                advanceAfterSmsRoleGranted(notifGranted)
                return@launch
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
    }

    fun onToggleOemGuide() {
        hasUserInteractedWithOemGuide = true
        _uiState.update { it.copy(isOemGuideExpanded = !it.isOemGuideExpanded) }
    }

    fun onSelectOemSkin(skin: OemSkin) {
        hasUserInteractedWithOemGuide = true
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
        completeOnboardingAndStartInboxSorting(
            refreshContactTitles = shouldRefreshContactTitlesOnCompletion,
            checkContactsPermissionOnIo = !shouldRefreshContactTitlesOnCompletion,
        )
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
                quickSetupPreferencesStore.persistChanges(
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

    fun onSelectPromotionsRetentionWindow(window: FolderRetentionWindow) {
        _uiState.update { current ->
            current.copy(quickSetup = current.quickSetup.copy(promotionsRetentionWindow = window))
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

    fun onImportSystemBlocklistClicked() {
        val currentImport = _uiState.value.systemBlocklistImport
        if (currentImport.isImporting || !_uiState.value.isSmsRoleHeld) return
        _uiState.update { current ->
            current.copy(
                systemBlocklistImport =
                    current.systemBlocklistImport.copy(
                        isImporting = true,
                    ),
            )
        }
        viewModelScope.launch {
            val result =
                withContext(ioDispatcher) {
                    systemBlocklistImporter.importSystemBlockedNumbers()
                }
            when (result) {
                is OnboardingSystemBlocklistImportResult.Imported -> {
                    _uiState.update { current ->
                        current.copy(
                            systemBlocklistImport =
                                current.systemBlocklistImport.copy(
                                    importableCount = 0,
                                    isImporting = false,
                                    importedCount = result.importedCount,
                                ),
                            statusAnnouncement =
                                OnboardingUiText.PluralResource(
                                    R.plurals.onboarding_quick_setup_system_blocklist_imported,
                                    result.importedCount,
                                ),
                        )
                    }
                }

                OnboardingSystemBlocklistImportResult.Unavailable,
                OnboardingSystemBlocklistImportResult.Failed,
                -> {
                    _uiState.update { current ->
                        current.copy(
                            systemBlocklistImport =
                                current.systemBlocklistImport.copy(
                                    importableCount = 0,
                                    isImporting = false,
                                ),
                            statusAnnouncement =
                                OnboardingUiText.Resource(
                                    R.string.onboarding_quick_setup_system_blocklist_unavailable,
                                ),
                        )
                    }
                }
            }
        }
    }

    fun onDismissSystemBlocklistImportClicked() {
        _uiState.update { current ->
            current.copy(
                systemBlocklistImport = current.systemBlocklistImport.copy(isDismissed = true),
            )
        }
    }

    private fun refreshQuickSetupSystemBlocklistStatus() {
        if (!_uiState.value.isSmsRoleHeld) return
        if (_uiState.value.systemBlocklistImport.isDismissed || _uiState.value.systemBlocklistImport.importedCount != null) {
            return
        }
        viewModelScope.launch {
            val status =
                withContext(ioDispatcher) {
                    if (!smsRoleController.isSmsRoleHeld()) {
                        OnboardingSystemBlocklistStatus(available = false, importableCount = 0)
                    } else {
                        systemBlocklistImporter.inspectImportableNumbers()
                    }
                }
            _uiState.update { current ->
                if (current.systemBlocklistImport.isDismissed || current.systemBlocklistImport.importedCount != null) {
                    current
                } else {
                    current.copy(
                        systemBlocklistImport =
                            current.systemBlocklistImport.copy(
                                importableCount = if (status.available) status.importableCount else 0,
                            ),
                    )
                }
            }
        }
    }

    private fun advanceToQuickSetupStep() {
        _uiState.update {
            it.copy(
                step = OnboardingStep.QUICK_SETUP,
                statusAnnouncement = OnboardingUiText.Resource(R.string.onboarding_status_optional_quick_setup),
            )
        }
        refreshQuickSetupSystemBlocklistStatus()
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

    private fun advanceAfterSmsRoleGranted(notifGranted: Boolean) {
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

    private fun completeOnboardingAndStartInboxSorting(
        refreshContactTitles: Boolean = false,
        checkContactsPermissionOnIo: Boolean = false,
        beforeComplete: (suspend () -> Unit)? = null,
    ) {
        foregroundResumeJob?.cancel()
        viewModelScope.launch {
            val (roleHeld, shouldRefreshContacts) =
                withContext(ioDispatcher) {
                    val held = smsRoleController.isSmsRoleHeld()
                    val refreshContacts =
                        refreshContactTitles ||
                            (checkContactsPermissionOnIo && contactsResolver?.hasReadContactsPermission() == true)
                    held to refreshContacts
                }
            if (!roleHeld) {
                handleSmsRoleRequestResultSuspend()
                return@launch
            }
            beforeComplete?.invoke()
            onboardingStateStore.markOnboardingCompleted()
            backgroundInboxSorter.startInitialSortIfAuthorized()
            if (shouldRefreshContacts) {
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

private fun OnboardingUiState.applySmsRoleDenied(refreshedSource: InstallSourceClassification): OnboardingUiState =
    if (refreshedSource.isRestrictedSettingsGuarded) {
        val returnedFromFinalAttempt = step == OnboardingStep.FINAL_GRANT
        copy(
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
        copy(
            installSource = refreshedSource,
            isSmsRoleHeld = false,
            step = OnboardingStep.EXPLANATION,
            awaitingReturnFromAppInfo = false,
            statusAnnouncement =
                OnboardingUiText.Resource(
                    R.string.onboarding_status_default_sms_required,
                    listOf(appName),
                ),
        )
    }

private suspend fun OnboardingQuickSetupPreferencesStore.persistChanges(
    baseline: OnboardingQuickSetupPreferences,
    updated: OnboardingQuickSetupPreferences,
) {
    if (updated.themePreference != baseline.themePreference) {
        setThemePreference(updated.themePreference)
    }
    if (updated.defaultInboxTab != baseline.defaultInboxTab) {
        setDefaultInboxTab(updated.defaultInboxTab)
    }
    if (updated.otpRetentionWindow != baseline.otpRetentionWindow) {
        setOtpRetentionWindow(updated.otpRetentionWindow)
    }
    if (updated.promotionsRetentionWindow != baseline.promotionsRetentionWindow) {
        setPromotionsRetentionWindow(updated.promotionsRetentionWindow)
    }
    if (updated.hideNotificationPreviews != baseline.hideNotificationPreviews) {
        setHideNotificationPreviews(updated.hideNotificationPreviews)
    }
    if (updated.wholeAppFlagSecureEnabled != baseline.wholeAppFlagSecureEnabled) {
        setWholeAppFlagSecureEnabled(updated.wholeAppFlagSecureEnabled)
    }
    if (updated.hidePassbookBalances != baseline.hidePassbookBalances) {
        setHidePassbookBalances(updated.hidePassbookBalances)
    }
}
