package com.mysmsapp.privatesms

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * App-level persisted security preferences read by [MainActivity] without opening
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
class SharedPreferencesAppSecurityPreferencesStore(
    context: Context,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AppSecurityPreferencesStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        context = context,
        ioDispatcher = Dispatchers.IO,
    )

    private val appContext: Context = context.applicationContext ?: context
    private val stateLock = Any()
    private var hydrated: Boolean = false
    private var writtenBeforeHydration: Boolean = false

    private val storeScope =
        CoroutineScope(
            SupervisorJob() + ioDispatcher + CoroutineExceptionHandler { _, _ -> },
        )

    private val wholeAppFlagSecureState = MutableStateFlow(DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED)

    override val wholeAppFlagSecureEnabled: StateFlow<Boolean> = wholeAppFlagSecureState.asStateFlow()

    init {
        storeScope.launch {
            val persisted =
                runCatching {
                    appContext
                        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .getBoolean(KEY_WHOLE_APP_FLAG_SECURE_ENABLED, DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED)
                }.getOrNull()
            synchronized(stateLock) {
                hydrated = true
                if (persisted != null && !writtenBeforeHydration) {
                    wholeAppFlagSecureState.value = persisted
                }
            }
        }
    }

    override fun setWholeAppFlagSecureEnabled(enabled: Boolean) {
        synchronized(stateLock) {
            if (!hydrated) {
                writtenBeforeHydration = true
            }
            wholeAppFlagSecureState.value = enabled
        }
        storeScope.launch {
            val latest = synchronized(stateLock) { wholeAppFlagSecureState.value }
            runCatching {
                appContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_WHOLE_APP_FLAG_SECURE_ENABLED, latest)
                    .apply()
            }
        }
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
