package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists the user's opt-in SMS delivery reports preference inside encrypted [AppMetadataDao].
 * Defaults to `false` (disabled) until explicitly enabled in Settings.
 */
@Singleton
class SmsDeliveryReportPreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observeEnabled(): Flow<Boolean> =
            appMetadataDao.observeByKey(KEY_SMS_DELIVERY_REPORTS_ENABLED).map { entity ->
                entity?.metadataValue?.toBooleanStrictOrNull() ?: DEFAULT_ENABLED
            }

        suspend fun isEnabled(): Boolean =
            appMetadataDao.getByKey(KEY_SMS_DELIVERY_REPORTS_ENABLED)?.metadataValue?.toBooleanStrictOrNull()
                ?: DEFAULT_ENABLED

        suspend fun setEnabled(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val existing = appMetadataDao.getByKey(KEY_SMS_DELIVERY_REPORTS_ENABLED)
            appMetadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = KEY_SMS_DELIVERY_REPORTS_ENABLED,
                    metadataValue = enabled.toString(),
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
        }

        companion object {
            const val KEY_SMS_DELIVERY_REPORTS_ENABLED = "sms_delivery_reports_enabled"
            const val DEFAULT_ENABLED = false
        }
    }
