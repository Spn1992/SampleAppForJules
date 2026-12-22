package com.mysmsapp.privatesms

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class InMemoryOtpExpiryPreferencesStore(
    initialExpiryMinutes: Int = DEFAULT_OTP_EXPIRY_MINUTES,
) : OtpExpiryPreferencesStore {
    private val expiryMinutesState = MutableStateFlow(normalizeOtpExpiryMinutes(initialExpiryMinutes))

    override val expiryMinutes: StateFlow<Int> = expiryMinutesState.asStateFlow()

    override fun setExpiryMinutes(minutes: Int) {
        expiryMinutesState.value = normalizeOtpExpiryMinutes(minutes)
    }

    override fun clearAll() {
        expiryMinutesState.value = DEFAULT_OTP_EXPIRY_MINUTES
    }
}
