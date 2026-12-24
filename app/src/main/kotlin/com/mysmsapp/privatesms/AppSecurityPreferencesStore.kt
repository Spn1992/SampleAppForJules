package com.mysmsapp.privatesms

import android.content.Context
import androidx.core.content.edit
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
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

    val otpClipboardAutoClearSeconds: StateFlow<Int>
        get() = MutableStateFlow(0)

    /**
     * Optional incognito keyboard preference requesting IMEs not to learn typed text via
     * `EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING`. Defaults to `false`.
     */
    val incognitoKeyboardEnabled: StateFlow<Boolean>
        get() = MutableStateFlow(false)

    fun isWholeAppFlagSecureEnabled(): Boolean = wholeAppFlagSecureEnabled.value

    fun isIncognitoKeyboardEnabled(): Boolean = incognitoKeyboardEnabled.value

    fun setWholeAppFlagSecureEnabled(enabled: Boolean)

    fun setOtpClipboardAutoClearSeconds(seconds: Int) = Unit

    fun setIncognitoKeyboardEnabled(enabled: Boolean) = Unit

    fun clearAll() = Unit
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

    private data class PersistedSecurityPreferences(
        val wholeAppFlagSecureEnabled: Boolean,
        val otpClipboardAutoClearSeconds: Int,
        val incognitoKeyboardEnabled: Boolean,
    )

    private val appContext: Context = context.applicationContext ?: context
    private val stateLock = Any()
    private var hydrated: Boolean = false
    private var flagSecureWrittenBeforeHydration: Boolean = false
    private var otpAutoClearWrittenBeforeHydration: Boolean = false
    private var incognitoKeyboardWrittenBeforeHydration: Boolean = false

    private val storeScope =
        CoroutineScope(
            SupervisorJob() + ioDispatcher + CoroutineExceptionHandler { _, _ -> },
        )

    private val wholeAppFlagSecureState = MutableStateFlow(DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED)
    private val otpClipboardAutoClearState = MutableStateFlow(DEFAULT_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)
    private val incognitoKeyboardState = MutableStateFlow(DEFAULT_INCOGNITO_KEYBOARD_ENABLED)

    override val wholeAppFlagSecureEnabled: StateFlow<Boolean> = wholeAppFlagSecureState.asStateFlow()
    override val otpClipboardAutoClearSeconds: StateFlow<Int> = otpClipboardAutoClearState.asStateFlow()
    override val incognitoKeyboardEnabled: StateFlow<Boolean> = incognitoKeyboardState.asStateFlow()

    private val erasureListener: () -> Unit = { clearAll() }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
        storeScope.launch {
            val persisted =
                runCatching {
                    val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    PersistedSecurityPreferences(
                        wholeAppFlagSecureEnabled =
                            prefs.getBoolean(
                                KEY_WHOLE_APP_FLAG_SECURE_ENABLED,
                                DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED,
                            ),
                        otpClipboardAutoClearSeconds =
                            prefs
                                .getInt(
                                    KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS,
                                    DEFAULT_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS,
                                ).coerceAtLeast(0),
                        incognitoKeyboardEnabled =
                            prefs.getBoolean(
                                KEY_INCOGNITO_KEYBOARD_ENABLED,
                                DEFAULT_INCOGNITO_KEYBOARD_ENABLED,
                            ),
                    )
                }.getOrNull()
            synchronized(stateLock) {
                hydrated = true
                if (persisted != null) {
                    if (!flagSecureWrittenBeforeHydration) {
                        wholeAppFlagSecureState.value = persisted.wholeAppFlagSecureEnabled
                    }
                    if (!otpAutoClearWrittenBeforeHydration) {
                        otpClipboardAutoClearState.value = persisted.otpClipboardAutoClearSeconds
                    }
                    if (!incognitoKeyboardWrittenBeforeHydration) {
                        incognitoKeyboardState.value = persisted.incognitoKeyboardEnabled
                    }
                }
            }
        }
    }

    override fun setWholeAppFlagSecureEnabled(enabled: Boolean) {
        synchronized(stateLock) {
            if (!hydrated) {
                flagSecureWrittenBeforeHydration = true
            }
            wholeAppFlagSecureState.value = enabled
        }
        storeScope.launch {
            val latest = synchronized(stateLock) { wholeAppFlagSecureState.value }
            runCatching {
                appContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit {
                        putBoolean(KEY_WHOLE_APP_FLAG_SECURE_ENABLED, latest)
                    }
            }
        }
    }

    override fun setOtpClipboardAutoClearSeconds(seconds: Int) {
        val sanitized = seconds.coerceAtLeast(0)
        synchronized(stateLock) {
            if (!hydrated) {
                otpAutoClearWrittenBeforeHydration = true
            }
            otpClipboardAutoClearState.value = sanitized
        }
        storeScope.launch {
            val latest = synchronized(stateLock) { otpClipboardAutoClearState.value }
            runCatching {
                appContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit {
                        putInt(KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS, latest)
                    }
            }
        }
    }

    override fun setIncognitoKeyboardEnabled(enabled: Boolean) {
        synchronized(stateLock) {
            if (!hydrated) {
                incognitoKeyboardWrittenBeforeHydration = true
            }
            incognitoKeyboardState.value = enabled
        }
        storeScope.launch {
            val latest = synchronized(stateLock) { incognitoKeyboardState.value }
            runCatching {
                appContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit {
                        putBoolean(KEY_INCOGNITO_KEYBOARD_ENABLED, latest)
                    }
            }
        }
    }

    override fun clearAll() {
        synchronized(stateLock) {
            if (!hydrated) {
                flagSecureWrittenBeforeHydration = true
                otpAutoClearWrittenBeforeHydration = true
                incognitoKeyboardWrittenBeforeHydration = true
            }
            wholeAppFlagSecureState.value = DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED
            otpClipboardAutoClearState.value = DEFAULT_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS
            incognitoKeyboardState.value = DEFAULT_INCOGNITO_KEYBOARD_ENABLED
        }
        runCatching {
            appContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit(commit = true) {
                    clear()
                }
        }
    }

    companion object {
        internal const val PREFS_NAME = "privatesms_app_security_prefs"
        internal const val KEY_WHOLE_APP_FLAG_SECURE_ENABLED = "whole_app_flag_secure_enabled"
        internal const val DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED = false
        internal const val KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS = "otp_clipboard_auto_clear_seconds"
        internal const val DEFAULT_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS = 0
        internal const val KEY_INCOGNITO_KEYBOARD_ENABLED = "incognito_keyboard_enabled"
        internal const val DEFAULT_INCOGNITO_KEYBOARD_ENABLED = false
    }
}
