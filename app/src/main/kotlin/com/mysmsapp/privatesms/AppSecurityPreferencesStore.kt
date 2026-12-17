package com.mysmsapp.privatesms

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * App-level persisted security preferences read eagerly by [MainActivity] without opening
 * SQLCipher on cold start.
 */
interface AppSecurityPreferencesStore {
    /**
     * Optional whole-app `FLAG_SECURE` screen-capture protection preference.
     * Defaults to `false` so standard inbox screenshots remain possible unless opted in,
     * while sensitive screens (Vault, Finance, OTPs, App Lock) always enforce their own
     * reference-counted `FLAG_SECURE` tokens independently.
     */
    val wholeAppFlagSecureEnabled: StateFlow<Boolean>

    fun isWholeAppFlagSecureEnabled(): Boolean = wholeAppFlagSecureEnabled.value

    fun setWholeAppFlagSecureEnabled(enabled: Boolean)
}

@Singleton
class SharedPreferencesAppSecurityPreferencesStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : AppSecurityPreferencesStore {
        private val preferences =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        private val wholeAppFlagSecureState =
            MutableStateFlow(
                preferences.getBoolean(KEY_WHOLE_APP_FLAG_SECURE_ENABLED, DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED),
            )

        override val wholeAppFlagSecureEnabled: StateFlow<Boolean> = wholeAppFlagSecureState.asStateFlow()

        override fun setWholeAppFlagSecureEnabled(enabled: Boolean) {
            preferences.edit().putBoolean(KEY_WHOLE_APP_FLAG_SECURE_ENABLED, enabled).apply()
            wholeAppFlagSecureState.value = enabled
        }

        companion object {
            internal const val PREFS_NAME = "privatesms_app_security_prefs"
            internal const val KEY_WHOLE_APP_FLAG_SECURE_ENABLED = "whole_app_flag_secure_enabled"
            internal const val DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED = false
        }
    }

class InMemoryAppSecurityPreferencesStore(
    initialWholeAppFlagSecureEnabled: Boolean = false,
) : AppSecurityPreferencesStore {
    private val wholeAppFlagSecureState = MutableStateFlow(initialWholeAppFlagSecureEnabled)

    override val wholeAppFlagSecureEnabled: StateFlow<Boolean> = wholeAppFlagSecureState.asStateFlow()

    override fun setWholeAppFlagSecureEnabled(enabled: Boolean) {
        wholeAppFlagSecureState.value = enabled
    }
}
