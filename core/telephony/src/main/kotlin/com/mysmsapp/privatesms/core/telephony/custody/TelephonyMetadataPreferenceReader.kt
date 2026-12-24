package com.mysmsapp.privatesms.core.telephony.custody

import android.content.Context
import android.os.UserManager
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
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
@Suppress("LongParameterList", "TooManyFunctions")
class TelephonyMetadataPreferenceReader private constructor(
    private val context: Context?,
    private val appMetadataDaoProvider: (() -> AppMetadataDao?)?,
    private val deliveryReportsOverride: (() -> Boolean)?,
    private val quarantineUnknownSendersOverride: (() -> Boolean)?,
    private val quarantineUnknownSendersModeOverride: (() -> UnknownSenderQuarantineMode)? = null,
    private val mmsAutoDownloadOverride: (() -> Boolean)? = null,
    private val mmsAutoDownloadRoamingOverride: (() -> Boolean)? = null,
    private val otpClipboardAutoClearSecondsOverride: (() -> Int)? = null,
    private val smsSimpleCharactersOverride: (() -> Boolean)? = null,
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
        mmsAutoDownloadOverride = null,
        mmsAutoDownloadRoamingOverride = null,
    )

    constructor(
        context: Context? = null,
        appMetadataDao: AppMetadataDao?,
    ) : this(
        context = context,
        appMetadataDaoProvider = appMetadataDao?.let { dao -> { dao } },
        deliveryReportsOverride = null,
        quarantineUnknownSendersOverride = null,
        mmsAutoDownloadOverride = null,
        mmsAutoDownloadRoamingOverride = null,
    )

    fun isSmsDeliveryReportsEnabled(): Boolean =
        deliveryReportsOverride?.let { override ->
            runCatching { override() }.getOrDefault(DEFAULT_ENABLED)
        } ?: readBooleanBlocking(KEY_SMS_DELIVERY_REPORTS_ENABLED, DEFAULT_ENABLED)

    suspend fun isSmsDeliveryReportsEnabledSuspend(): Boolean =
        deliveryReportsOverride?.let { override ->
            runCatching { override() }.getOrDefault(DEFAULT_ENABLED)
        } ?: readBooleanSuspend(KEY_SMS_DELIVERY_REPORTS_ENABLED, DEFAULT_ENABLED)

    suspend fun isSmsSimpleCharactersEnabledSuspend(): Boolean =
        smsSimpleCharactersOverride?.let { override ->
            runCatching { override() }.getOrDefault(DEFAULT_ENABLED)
        } ?: readBooleanSuspend(KEY_SMS_SIMPLE_CHARACTERS_ENABLED, DEFAULT_ENABLED)

    suspend fun getQuarantineUnknownSendersModeSuspend(): UnknownSenderQuarantineMode =
        quarantineUnknownSendersModeOverride?.let { override ->
            runCatching { override() }.getOrDefault(UnknownSenderQuarantineMode.OFF)
        }
            ?: quarantineUnknownSendersOverride?.let { override ->
                val enabled = runCatching { override() }.getOrDefault(DEFAULT_ENABLED)
                if (enabled) UnknownSenderQuarantineMode.ALL else UnknownSenderQuarantineMode.OFF
            }
            ?: readUnknownSenderQuarantineModeSuspend()

    fun isMmsAutoDownloadEnabled(): Boolean =
        mmsAutoDownloadOverride?.let { override ->
            runCatching { override() }.getOrDefault(DEFAULT_MMS_AUTO_DOWNLOAD_ENABLED)
        } ?: readBooleanBlocking(KEY_MMS_AUTO_DOWNLOAD_ENABLED, DEFAULT_MMS_AUTO_DOWNLOAD_ENABLED)

    suspend fun isMmsAutoDownloadEnabledSuspend(): Boolean =
        mmsAutoDownloadOverride?.let { override ->
            runCatching { override() }.getOrDefault(DEFAULT_MMS_AUTO_DOWNLOAD_ENABLED)
        } ?: readBooleanSuspend(KEY_MMS_AUTO_DOWNLOAD_ENABLED, DEFAULT_MMS_AUTO_DOWNLOAD_ENABLED)

    fun isMmsAutoDownloadRoamingEnabled(): Boolean =
        mmsAutoDownloadRoamingOverride?.let { override ->
            if (!isUserUnlockedSafely()) {
                DEFAULT_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED
            } else {
                runCatching { override() }.getOrDefault(DEFAULT_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED)
            }
        } ?: readBooleanBlocking(
            key = KEY_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED,
            defaultValue = DEFAULT_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED,
        )

    suspend fun isMmsAutoDownloadRoamingEnabledSuspend(): Boolean =
        mmsAutoDownloadRoamingOverride?.let { override ->
            if (!isUserUnlockedSafely()) {
                DEFAULT_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED
            } else {
                runCatching { override() }.getOrDefault(DEFAULT_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED)
            }
        } ?: readBooleanSuspend(
            key = KEY_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED,
            defaultValue = DEFAULT_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED,
        )

    fun shouldAutoDownloadMms(isRoaming: Boolean): Boolean =
        if (isRoaming) {
            isMmsAutoDownloadEnabled() && isMmsAutoDownloadRoamingEnabled()
        } else {
            isMmsAutoDownloadEnabled()
        }

    suspend fun shouldAutoDownloadMmsSuspend(isRoaming: Boolean): Boolean =
        if (isRoaming) {
            isMmsAutoDownloadEnabledSuspend() && isMmsAutoDownloadRoamingEnabledSuspend()
        } else {
            isMmsAutoDownloadEnabledSuspend()
        }

    suspend fun getOtpClipboardAutoClearSecondsSuspend(): Int =
        otpClipboardAutoClearSecondsOverride?.let { override ->
            runCatching { override() }
                .getOrDefault(DEFAULT_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)
                .coerceAtLeast(0)
        } ?: readIntSuspend(
            key = KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS,
            defaultValue = DEFAULT_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS,
        )

    private fun readBooleanBlocking(
        key: String,
        defaultValue: Boolean = DEFAULT_ENABLED,
    ): Boolean {
        if (!isUserUnlockedSafely()) return defaultValue
        val provider = appMetadataDaoProvider ?: return defaultValue
        return runCatching {
            val dao = provider() ?: return defaultValue
            runBlocking(Dispatchers.IO) {
                parseBooleanMetadata(dao.getByKey(key)?.metadataValue, defaultValue)
            }
        }.getOrDefault(defaultValue)
    }

    private suspend fun readBooleanSuspend(
        key: String,
        defaultValue: Boolean = DEFAULT_ENABLED,
    ): Boolean {
        if (!isUserUnlockedSafely()) return defaultValue
        val provider = appMetadataDaoProvider ?: return defaultValue
        return runCatching {
            val dao = provider() ?: return defaultValue
            parseBooleanMetadata(dao.getByKey(key)?.metadataValue, defaultValue)
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            defaultValue
        }
    }

    private suspend fun readUnknownSenderQuarantineModeSuspend(): UnknownSenderQuarantineMode {
        if (!isUserUnlockedSafely()) return UnknownSenderQuarantineMode.OFF
        val provider = appMetadataDaoProvider ?: return UnknownSenderQuarantineMode.OFF
        return runCatching {
            val dao = provider() ?: return UnknownSenderQuarantineMode.OFF
            UnknownSenderQuarantineMode.fromMetadataValue(
                dao.getByKey(KEY_QUARANTINE_UNKNOWN_SENDERS)?.metadataValue,
            )
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            UnknownSenderQuarantineMode.OFF
        }
    }

    private suspend fun readIntSuspend(
        key: String,
        defaultValue: Int,
    ): Int {
        if (!isUserUnlockedSafely()) return defaultValue
        val provider = appMetadataDaoProvider ?: return defaultValue
        return runCatching {
            val dao = provider() ?: return defaultValue
            parseNonNegativeIntMetadata(dao.getByKey(key)?.metadataValue, defaultValue)
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            defaultValue
        }
    }

    private fun parseNonNegativeIntMetadata(
        rawValue: String?,
        defaultValue: Int,
    ): Int = rawValue?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: defaultValue

    private fun isUserUnlockedSafely(): Boolean {
        val ctx = context ?: return true
        return runCatching {
            val userManager = ctx.getSystemService(UserManager::class.java)
            userManager == null || userManager.isUserUnlocked
        }.getOrDefault(false)
    }

    private fun parseBooleanMetadata(
        rawValue: String?,
        defaultValue: Boolean = DEFAULT_ENABLED,
    ): Boolean = rawValue?.trim()?.lowercase(Locale.ROOT)?.toBooleanStrictOrNull() ?: defaultValue

    companion object {
        const val KEY_SMS_DELIVERY_REPORTS_ENABLED = "sms_delivery_reports_enabled"
        const val KEY_SMS_SIMPLE_CHARACTERS_ENABLED = "sms_simple_characters_enabled"
        const val KEY_QUARANTINE_UNKNOWN_SENDERS = "blocking_quarantine_unknown_senders"
        const val KEY_MMS_AUTO_DOWNLOAD_ENABLED = "mms_auto_download_enabled"
        const val KEY_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED = "mms_auto_download_roaming_enabled"
        const val KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS = "otp_clipboard_auto_clear_seconds"
        const val DEFAULT_ENABLED = false
        const val DEFAULT_MMS_AUTO_DOWNLOAD_ENABLED = true
        const val DEFAULT_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED = false
        const val DEFAULT_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS = 0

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
            mmsAutoDownloadEnabled: Boolean = DEFAULT_MMS_AUTO_DOWNLOAD_ENABLED,
            mmsAutoDownloadRoamingEnabled: Boolean = DEFAULT_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED,
            otpClipboardAutoClearSeconds: Int = DEFAULT_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS,
            smsSimpleCharactersEnabled: Boolean = DEFAULT_ENABLED,
            quarantineUnknownSendersMode: UnknownSenderQuarantineMode? = null,
        ): TelephonyMetadataPreferenceReader =
            TelephonyMetadataPreferenceReader(
                context = null,
                appMetadataDaoProvider = null,
                deliveryReportsOverride = { smsDeliveryReportsEnabled },
                quarantineUnknownSendersOverride =
                    if (quarantineUnknownSendersMode == null) {
                        { quarantineUnknownSendersEnabled }
                    } else {
                        null
                    },
                quarantineUnknownSendersModeOverride =
                    quarantineUnknownSendersMode?.let { mode -> { mode } },
                mmsAutoDownloadOverride = { mmsAutoDownloadEnabled },
                mmsAutoDownloadRoamingOverride = { mmsAutoDownloadRoamingEnabled },
                otpClipboardAutoClearSecondsOverride = { otpClipboardAutoClearSeconds },
                smsSimpleCharactersOverride = { smsSimpleCharactersEnabled },
            )
    }
}
