package com.mysmsapp.privatesms.core.logging

import android.util.Log
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Scrubs OTPs, phone numbers, currency amounts, emails, and account digits before any diagnostic output.
 * Per SPEC.md Sections 3, 4.4, and 5.1: message bodies, OTPs, phone numbers, amounts, and search terms
 * MUST NEVER appear in logs.
 */
object SensitiveDataRedactor {
    private val emailRegex = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    private val currencyRegex = Regex("(?i)(?:rs\\.?|inr|₹|\\$)\\s*[0-9,]+(?:\\.[0-9]{1,2})?")
    private val phoneOrLongDigitsRegex = Regex("(?:\\+?\\d[\\d\\s\\-]{7,}\\d)")
    private val otpNumericRegex = Regex("\\b\\d{4,8}\\b")

    fun redact(raw: String): String =
        raw
            .replace(emailRegex, "[REDACTED_EMAIL]")
            .replace(currencyRegex, "[REDACTED_AMOUNT]")
            .replace(phoneOrLongDigitsRegex, "[REDACTED_NUMBER]")
            .replace(otpNumericRegex, "[REDACTED_CODE]")
}

interface AppLogger {
    fun info(tag: String, event: String)
    fun warn(tag: String, event: String)
    fun error(tag: String, event: String, throwableClass: String? = null)
}

@Singleton
class PrivacySafeLogger @Inject constructor() : AppLogger {
    override fun info(tag: String, event: String) {
        Log.i(sanitizeTag(tag), SensitiveDataRedactor.redact(event))
    }

    override fun warn(tag: String, event: String) {
        Log.w(sanitizeTag(tag), SensitiveDataRedactor.redact(event))
    }

    override fun error(tag: String, event: String, throwableClass: String?) {
        val suffix = throwableClass?.let { " (exception=$it)" }.orEmpty()
        Log.e(sanitizeTag(tag), SensitiveDataRedactor.redact(event) + suffix)
    }

    private fun sanitizeTag(tag: String): String = tag.take(23)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LoggingModule {
    @Binds
    @Singleton
    abstract fun bindAppLogger(impl: PrivacySafeLogger): AppLogger
}
