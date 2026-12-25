package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import kotlin.math.abs

/**
 * Hilt multibound bridge allowing preference stores outside SQLCipher `app_metadata`
 * (e.g., DataStore or SharedPreferences stores) to export and restore allowlisted user
 * preferences without introducing reverse module dependencies from `:feature:backup`.
 */
interface BackupExternalPreferencesContributor {
    /**
     * Explicit set of [BackupSettingsAllowlist]-permitted keys owned by this store.
     */
    val managedKeys: Set<String>

    /**
     * Exports current key-value pairs from the external store for inclusion in `PSMSBK01` headers.
     */
    suspend fun exportPreferences(): Map<String, String>

    /**
     * Restores allowlisted key-value pairs into the external store using the store's own
     * validation/normalization rules. Returns the number of preferences applied.
     */
    suspend fun restorePreferences(preferences: Map<String, String>): Int
}

/**
 * Default contributor bridging the app-local `privatesms_otp_expiry_prefs` SharedPreferences
 * store (`recent_otp_expiry_minutes`) without opening SQLCipher or touching DataStore.
 */
class SharedPreferencesOtpExpiryBackupContributor(
    context: Context,
) : BackupExternalPreferencesContributor {
    private val appContext: Context = context.applicationContext ?: context

    override val managedKeys: Set<String> = setOf(KEY_OTP_EXPIRY_MINUTES)

    override suspend fun exportPreferences(): Map<String, String> {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_OTP_EXPIRY_MINUTES)) {
            return emptyMap()
        }
        val stored = prefs.getInt(KEY_OTP_EXPIRY_MINUTES, DEFAULT_OTP_EXPIRY_MINUTES)
        val normalized = normalizeOtpExpiryMinutes(stored)
        return mapOf(KEY_OTP_EXPIRY_MINUTES to normalized.toString())
    }

    override suspend fun restorePreferences(preferences: Map<String, String>): Int {
        val raw = preferences[KEY_OTP_EXPIRY_MINUTES]?.trim()?.toIntOrNull() ?: return 0
        val normalized = normalizeOtpExpiryMinutes(raw)
        val persisted =
            appContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_OTP_EXPIRY_MINUTES, normalized)
                .commit()
        return if (persisted) 1 else 0
    }

    companion object {
        const val PREFS_NAME: String = "privatesms_otp_expiry_prefs"
        const val KEY_OTP_EXPIRY_MINUTES: String = "recent_otp_expiry_minutes"
        const val DEFAULT_OTP_EXPIRY_MINUTES: Int = 10
        val SUPPORTED_OTP_EXPIRY_MINUTES: List<Int> = listOf(5, 10, 15, 30)

        fun normalizeOtpExpiryMinutes(minutes: Int): Int =
            SUPPORTED_OTP_EXPIRY_MINUTES.minByOrNull { option -> abs(option - minutes) }
                ?: DEFAULT_OTP_EXPIRY_MINUTES
    }
}

/**
 * Default contributor bridging the app-local `private_sms_offers_prefs` SharedPreferences
 * store (`auto_remind_bookmarked_offers`) without introducing a module dependency on `:feature:offers`.
 */
class SharedPreferencesOffersAutoRemindBackupContributor(
    context: Context,
) : BackupExternalPreferencesContributor {
    private val appContext: Context = context.applicationContext ?: context

    override val managedKeys: Set<String> = setOf(KEY_AUTO_REMIND_BOOKMARKED_OFFERS)

    override suspend fun exportPreferences(): Map<String, String> {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_AUTO_REMIND_BOOKMARKED_OFFERS)) {
            return emptyMap()
        }
        val enabled = prefs.getBoolean(KEY_AUTO_REMIND_BOOKMARKED_OFFERS, DEFAULT_AUTO_REMIND_BOOKMARKED_OFFERS)
        return mapOf(KEY_AUTO_REMIND_BOOKMARKED_OFFERS to enabled.toString())
    }

    override suspend fun restorePreferences(preferences: Map<String, String>): Int {
        val parsed =
            preferences[KEY_AUTO_REMIND_BOOKMARKED_OFFERS]
                ?.trim()
                ?.lowercase()
                ?.toBooleanStrictOrNull()
                ?: return 0
        val persisted =
            appContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO_REMIND_BOOKMARKED_OFFERS, parsed)
                .commit()
        return if (persisted) 1 else 0
    }

    companion object {
        const val PREFS_NAME: String = "private_sms_offers_prefs"
        const val KEY_AUTO_REMIND_BOOKMARKED_OFFERS: String =
            BackupSettingsAllowlist.AUTO_REMIND_BOOKMARKED_OFFERS_KEY
        const val DEFAULT_AUTO_REMIND_BOOKMARKED_OFFERS: Boolean = true
    }
}
