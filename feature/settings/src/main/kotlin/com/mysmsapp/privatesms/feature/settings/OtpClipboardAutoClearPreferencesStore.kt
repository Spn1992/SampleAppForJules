package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists the user's opt-in OTP clipboard auto-clear delay (in seconds) inside encrypted
 * [AppMetadataDao].
 *
 * Defaults to `0` (disabled) so users explicitly opt in before copied OTPs are cleared
 * automatically after a timer.
 */
@Singleton
class OtpClipboardAutoClearPreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observeDelaySeconds(): Flow<Int> =
            appMetadataDao.observeByKey(KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS).map { entity ->
                normalizeDelaySeconds(entity?.metadataValue?.toIntOrNull())
            }

        fun observeExplicitDelaySeconds(): Flow<Int?> =
            appMetadataDao.observeByKey(KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS).map { entity ->
                entity?.metadataValue?.toIntOrNull()?.let(::normalizeDelaySeconds)
            }

        suspend fun getExplicitDelaySeconds(): Int? =
            appMetadataDao
                .getByKey(KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)
                ?.metadataValue
                ?.toIntOrNull()
                ?.let(::normalizeDelaySeconds)

        suspend fun getDelaySeconds(): Int =
            normalizeDelaySeconds(
                appMetadataDao
                    .getByKey(KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)
                    ?.metadataValue
                    ?.toIntOrNull(),
            )

        suspend fun setDelaySeconds(
            seconds: Int,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val sanitized = normalizeDelaySeconds(seconds)
            val existing = appMetadataDao.getByKey(KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)
            appMetadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS,
                    metadataValue = sanitized.toString(),
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
        }

        companion object {
            const val KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS = "otp_clipboard_auto_clear_seconds"
            const val DEFAULT_DELAY_SECONDS = 0
            val SUPPORTED_DELAY_OPTIONS_SECONDS: List<Int> = listOf(0, 30, 60, 120, 300)

            fun normalizeDelaySeconds(seconds: Int?): Int = (seconds ?: DEFAULT_DELAY_SECONDS).coerceAtLeast(0)

            fun formatDelayLabel(seconds: Int): String =
                when {
                    seconds <= 0 -> "Off"
                    seconds < 60 -> "${seconds}s"
                    seconds % 60 == 0 -> "${seconds / 60} min"
                    else -> "${seconds}s"
                }
        }
    }
