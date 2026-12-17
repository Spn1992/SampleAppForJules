package com.mysmsapp.privatesms

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

const val DEFAULT_OTP_EXPIRY_MINUTES: Int = 10
val SUPPORTED_OTP_EXPIRY_MINUTES: List<Int> = listOf(5, 10, 15, 30)

internal fun normalizeOtpExpiryMinutes(minutes: Int): Int =
    SUPPORTED_OTP_EXPIRY_MINUTES.minByOrNull { option -> kotlin.math.abs(option - minutes) }
        ?: DEFAULT_OTP_EXPIRY_MINUTES

/**
 * App-local persisted OTP expiry preference read by [MainActivity] and [RecentOtpsSection]
 * without touching SQLCipher or `:feature:settings`.
 */
interface OtpExpiryPreferencesStore {
    val expiryMinutes: StateFlow<Int>

    fun currentExpiryMinutes(): Int = expiryMinutes.value

    fun currentExpiryMillis(): Long = currentExpiryMinutes().toLong() * 60_000L

    fun setExpiryMinutes(minutes: Int)
}

@Singleton
class SharedPreferencesOtpExpiryPreferencesStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : OtpExpiryPreferencesStore {
        private val preferences =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        private val expiryMinutesState =
            MutableStateFlow(
                normalizeOtpExpiryMinutes(
                    preferences.getInt(KEY_OTP_EXPIRY_MINUTES, DEFAULT_OTP_EXPIRY_MINUTES),
                ),
            )

        override val expiryMinutes: StateFlow<Int> = expiryMinutesState.asStateFlow()

        override fun setExpiryMinutes(minutes: Int) {
            val normalized = normalizeOtpExpiryMinutes(minutes)
            preferences.edit().putInt(KEY_OTP_EXPIRY_MINUTES, normalized).apply()
            expiryMinutesState.value = normalized
        }

        companion object {
            internal const val PREFS_NAME = "privatesms_otp_expiry_prefs"
            internal const val KEY_OTP_EXPIRY_MINUTES = "recent_otp_expiry_minutes"
        }
    }

class InMemoryOtpExpiryPreferencesStore(
    initialExpiryMinutes: Int = DEFAULT_OTP_EXPIRY_MINUTES,
) : OtpExpiryPreferencesStore {
    private val expiryMinutesState = MutableStateFlow(normalizeOtpExpiryMinutes(initialExpiryMinutes))

    override val expiryMinutes: StateFlow<Int> = expiryMinutesState.asStateFlow()

    override fun setExpiryMinutes(minutes: Int) {
        expiryMinutesState.value = normalizeOtpExpiryMinutes(minutes)
    }
}
