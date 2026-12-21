package com.mysmsapp.privatesms

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class InMemoryAppSecurityPreferencesStore(
    initialWholeAppFlagSecureEnabled: Boolean = false,
    initialOtpClipboardAutoClearSeconds: Int = 0,
) : AppSecurityPreferencesStore {
    private val wholeAppFlagSecureState = MutableStateFlow(initialWholeAppFlagSecureEnabled)
    private val otpClipboardAutoClearState = MutableStateFlow(initialOtpClipboardAutoClearSeconds.coerceAtLeast(0))

    override val wholeAppFlagSecureEnabled: StateFlow<Boolean> = wholeAppFlagSecureState.asStateFlow()
    override val otpClipboardAutoClearSeconds: StateFlow<Int> = otpClipboardAutoClearState.asStateFlow()

    override fun setWholeAppFlagSecureEnabled(enabled: Boolean) {
        wholeAppFlagSecureState.value = enabled
    }

    override fun setOtpClipboardAutoClearSeconds(seconds: Int) {
        otpClipboardAutoClearState.value = seconds.coerceAtLeast(0)
    }

    override fun clearAll() {
        wholeAppFlagSecureState.value = false
        otpClipboardAutoClearState.value = 0
    }
}
