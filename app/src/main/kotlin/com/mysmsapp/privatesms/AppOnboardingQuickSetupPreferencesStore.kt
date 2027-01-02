package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.DefaultInboxTabPreferencesStore
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreferenceStore
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.feature.onboarding.OnboardingQuickSetupPreferences
import com.mysmsapp.privatesms.feature.onboarding.OnboardingQuickSetupPreferencesStore
import com.mysmsapp.privatesms.feature.settings.SettingsExperiencePreferencesStore
import com.mysmsapp.privatesms.feature.settings.WholeAppFlagSecurePreferencesStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production `:app` facade bridging `:feature:onboarding` Quick Setup preferences to the
 * underlying offline DataStore and encrypted `AppMetadataDao` stores without coupling
 * `:feature:onboarding` to `:feature:settings`, `:feature:finance`, or `:core:database`.
 */
@Singleton
class AppOnboardingQuickSetupPreferencesStore
    @Inject
    constructor(
        private val themePreferenceStore: ThemePreferenceStore,
        private val defaultInboxTabPreferencesStore: DefaultInboxTabPreferencesStore,
        private val retentionPreferencesStore: RetentionPreferencesStore,
        private val settingsExperiencePreferencesStore: SettingsExperiencePreferencesStore,
        private val wholeAppFlagSecurePreferencesStore: WholeAppFlagSecurePreferencesStore,
        private val passbookPrivacyPreferencesStore: PassbookPrivacyPreferencesStore,
    ) : OnboardingQuickSetupPreferencesStore {
        override val preferences: Flow<OnboardingQuickSetupPreferences> =
            combine(
                combine(
                    themePreferenceStore.themeState,
                    defaultInboxTabPreferencesStore.observeDefaultTab(),
                    retentionPreferencesStore.observePreferences(),
                    settingsExperiencePreferencesStore.observePreferences(),
                    wholeAppFlagSecurePreferencesStore.observeWholeAppFlagSecureEnabled(),
                ) { themeState, defaultTab, retentionPrefs, settingsPrefs, flagSecureEnabled ->
                    OnboardingQuickSetupPreferences(
                        themePreference = themeState.themePreference,
                        defaultInboxTab = defaultTab,
                        otpRetentionWindow = retentionPrefs.otp,
                        promotionsRetentionWindow = retentionPrefs.promotions,
                        hideNotificationPreviews = settingsPrefs.hideNotificationPreviews,
                        wholeAppFlagSecureEnabled = flagSecureEnabled,
                    )
                },
                passbookPrivacyPreferencesStore.observeHideBalancesDefault(),
            ) { partial, hidePassbookBalances ->
                partial.copy(hidePassbookBalances = hidePassbookBalances)
            }.distinctUntilChanged()

        override suspend fun setThemePreference(preference: ThemePreference) {
            themePreferenceStore.setThemePreference(preference)
        }

        override suspend fun setDefaultInboxTab(tab: InboxFilterTab) {
            defaultInboxTabPreferencesStore.setDefaultTab(tab)
        }

        override suspend fun setOtpRetentionWindow(window: OtpRetentionWindow) {
            retentionPreferencesStore.setOtpRetention(window)
        }

        override suspend fun setPromotionsRetentionWindow(window: FolderRetentionWindow) {
            retentionPreferencesStore.setPromotionsRetention(window)
        }

        override suspend fun setHideNotificationPreviews(enabled: Boolean) {
            settingsExperiencePreferencesStore.setHideNotificationPreviews(enabled)
        }

        override suspend fun setWholeAppFlagSecureEnabled(enabled: Boolean) {
            wholeAppFlagSecurePreferencesStore.setWholeAppFlagSecureEnabled(enabled)
        }

        override suspend fun setHidePassbookBalances(enabled: Boolean) {
            passbookPrivacyPreferencesStore.setHideBalancesDefault(enabled)
        }
    }
