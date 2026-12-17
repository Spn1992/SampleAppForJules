package com.mysmsapp.privatesms.core.telephony.custody

import android.content.Context
import android.os.UserManager
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Safely reads telephony-related boolean preferences from encrypted [AppMetadataDao].
 *
 * Fails closed to `false` when credential-encrypted storage is locked (e.g. during Direct Boot)
 * or when database access is unavailable.
 */
@Singleton
class TelephonyMetadataPreferenceReader private constructor(
    private val context: Context?,
    private val appMetadataDaoProvider: (() -> AppMetadataDao?)?,
    private val deliveryReportsOverride: (() -> Boolean)?,
    private val quarantineUnknownSendersOverride: (() -> Boolean)?,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        appMetadataDao: Lazy<AppMetadataDao>,
    ) : this(
        context = context,
        appMetadataDaoProvider = { appMetadataDao.get() },
        deliveryReportsOverride = null,
        quarantineUnknownSendersOverride = null,
    )

    constructor(
        context: Context? = null,
        appMetadataDao: AppMetadataDao?,
    ) : this(
        context = context,
        appMetadataDaoProvider = appMetadataDao?.let { dao -> { dao } },
        deliveryReportsOverride = null,
        quarantineUnknownSendersOverride = null,
    )

    fun isSmsDeliveryReportsEnabled(): Boolean =
        deliveryReportsOverride?.let { override ->
            runCatching { override() }.getOrDefault(DEFAULT_ENABLED)
        } ?: readBooleanBlocking(KEY_SMS_DELIVERY_REPORTS_ENABLED)

    suspend fun isSmsDeliveryReportsEnabledSuspend(): Boolean =
        deliveryReportsOverride?.let { override ->
            runCatching { override() }.getOrDefault(DEFAULT_ENABLED)
        } ?: readBooleanSuspend(KEY_SMS_DELIVERY_REPORTS_ENABLED)

    fun isQuarantineUnknownSendersEnabled(): Boolean =
        quarantineUnknownSendersOverride?.let { override ->
            runCatching { override() }.getOrDefault(DEFAULT_ENABLED)
        } ?: readBooleanBlocking(KEY_QUARANTINE_UNKNOWN_SENDERS)

    suspend fun isQuarantineUnknownSendersEnabledSuspend(): Boolean =
        quarantineUnknownSendersOverride?.let { override ->
            runCatching { override() }.getOrDefault(DEFAULT_ENABLED)
        } ?: readBooleanSuspend(KEY_QUARANTINE_UNKNOWN_SENDERS)

    private fun readBooleanBlocking(key: String): Boolean {
        if (!isUserUnlockedSafely()) return DEFAULT_ENABLED
        val provider = appMetadataDaoProvider ?: return DEFAULT_ENABLED
        return runCatching {
            val dao = provider() ?: return DEFAULT_ENABLED
            runBlocking(Dispatchers.IO) {
                parseBooleanMetadata(dao.getByKey(key)?.metadataValue)
            }
        }.getOrDefault(DEFAULT_ENABLED)
    }

    private suspend fun readBooleanSuspend(key: String): Boolean {
        if (!isUserUnlockedSafely()) return DEFAULT_ENABLED
        val provider = appMetadataDaoProvider ?: return DEFAULT_ENABLED
        return runCatching {
            val dao = provider() ?: return DEFAULT_ENABLED
            parseBooleanMetadata(dao.getByKey(key)?.metadataValue)
        }.getOrDefault(DEFAULT_ENABLED)
    }

    private fun isUserUnlockedSafely(): Boolean {
        val ctx = context ?: return true
        return runCatching {
            val userManager = ctx.getSystemService(UserManager::class.java)
            userManager == null || userManager.isUserUnlocked
        }.getOrDefault(false)
    }

    private fun parseBooleanMetadata(rawValue: String?): Boolean =
        rawValue?.trim()?.lowercase(Locale.ROOT)?.toBooleanStrictOrNull() ?: DEFAULT_ENABLED

    companion object {
        const val KEY_SMS_DELIVERY_REPORTS_ENABLED = "sms_delivery_reports_enabled"
        const val KEY_QUARANTINE_UNKNOWN_SENDERS = "blocking_quarantine_unknown_senders"
        const val DEFAULT_ENABLED = false

        fun defaultDisabled(): TelephonyMetadataPreferenceReader =
            TelephonyMetadataPreferenceReader(
                context = null,
                appMetadataDaoProvider = null,
                deliveryReportsOverride = null,
                quarantineUnknownSendersOverride = null,
            )

        fun fixed(
            smsDeliveryReportsEnabled: Boolean = DEFAULT_ENABLED,
            quarantineUnknownSendersEnabled: Boolean = DEFAULT_ENABLED,
        ): TelephonyMetadataPreferenceReader =
            TelephonyMetadataPreferenceReader(
                context = null,
                appMetadataDaoProvider = null,
                deliveryReportsOverride = { smsDeliveryReportsEnabled },
                quarantineUnknownSendersOverride = { quarantineUnknownSendersEnabled },
            )
    }
}
