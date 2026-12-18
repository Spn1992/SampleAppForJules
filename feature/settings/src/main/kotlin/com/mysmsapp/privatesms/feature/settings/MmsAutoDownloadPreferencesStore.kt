package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persisted MMS auto-download and multi-recipient group messaging settings.
 */
data class MmsAutoDownloadPreferences(
    val autoDownloadMms: Boolean = MmsAutoDownloadPreferencesStore.DEFAULT_AUTO_DOWNLOAD_MMS,
    val autoDownloadMmsWhenRoaming: Boolean = MmsAutoDownloadPreferencesStore.DEFAULT_AUTO_DOWNLOAD_MMS_ROAMING,
    val defaultMultiRecipientSendMode: String = MmsAutoDownloadPreferencesStore.DEFAULT_MULTI_RECIPIENT_SEND_MODE,
) {
    val groupMmsDefaultEnabled: Boolean
        get() = defaultMultiRecipientSendMode.equals(MmsAutoDownloadPreferencesStore.MODE_GROUP_MMS, ignoreCase = true)
}

/**
 * Persists user preferences for automatic MMS download (home and roaming) and default
 * multi-recipient send mode (`GROUP_MMS` vs `MASS_SMS`) inside encrypted [AppMetadataDao].
 * Home auto-download and Group MMS default to enabled, while roaming auto-download defaults
 * to `false` to prevent unexpected carrier charges.
 */
@Singleton
class MmsAutoDownloadPreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observePreferences(): Flow<MmsAutoDownloadPreferences> =
            combine(
                appMetadataDao.observeByKey(KEY_MMS_AUTO_DOWNLOAD_ENABLED),
                appMetadataDao.observeByKey(KEY_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED),
                appMetadataDao.observeByKey(KEY_MULTI_RECIPIENT_SEND_MODE),
            ) { homeEntity, roamingEntity, sendModeEntity ->
                MmsAutoDownloadPreferences(
                    autoDownloadMms =
                        homeEntity?.metadataValue?.toBooleanStrictOrNull() ?: DEFAULT_AUTO_DOWNLOAD_MMS,
                    autoDownloadMmsWhenRoaming =
                        roamingEntity?.metadataValue?.toBooleanStrictOrNull() ?: DEFAULT_AUTO_DOWNLOAD_MMS_ROAMING,
                    defaultMultiRecipientSendMode = normalizeMultiRecipientSendMode(sendModeEntity?.metadataValue),
                )
            }

        suspend fun getPreferences(): MmsAutoDownloadPreferences {
            val home =
                appMetadataDao
                    .getByKey(KEY_MMS_AUTO_DOWNLOAD_ENABLED)
                    ?.metadataValue
                    ?.toBooleanStrictOrNull()
                    ?: DEFAULT_AUTO_DOWNLOAD_MMS
            val roaming =
                appMetadataDao
                    .getByKey(KEY_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED)
                    ?.metadataValue
                    ?.toBooleanStrictOrNull()
                    ?: DEFAULT_AUTO_DOWNLOAD_MMS_ROAMING
            val sendMode =
                normalizeMultiRecipientSendMode(
                    appMetadataDao.getByKey(KEY_MULTI_RECIPIENT_SEND_MODE)?.metadataValue,
                )
            return MmsAutoDownloadPreferences(
                autoDownloadMms = home,
                autoDownloadMmsWhenRoaming = roaming,
                defaultMultiRecipientSendMode = sendMode,
            )
        }

        suspend fun setAutoDownloadMms(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsertBoolean(KEY_MMS_AUTO_DOWNLOAD_ENABLED, enabled, nowMillis)
        }

        suspend fun setAutoDownloadMmsWhenRoaming(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            upsertBoolean(KEY_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED, enabled, nowMillis)
        }

        suspend fun setGroupMmsDefaultEnabled(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val mode = if (enabled) MODE_GROUP_MMS else MODE_MASS_SMS
            setDefaultMultiRecipientSendMode(mode = mode, nowMillis = nowMillis)
        }

        suspend fun setDefaultMultiRecipientSendMode(
            mode: String,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_MULTI_RECIPIENT_SEND_MODE,
                value = normalizeMultiRecipientSendMode(mode),
                nowMillis = nowMillis,
            )
        }

        private suspend fun upsertBoolean(
            key: String,
            value: Boolean,
            nowMillis: Long,
        ) {
            appMetadataDao.upsertValue(
                key = key,
                value = value.toString(),
                nowMillis = nowMillis,
            )
        }

        companion object {
            const val KEY_MMS_AUTO_DOWNLOAD_ENABLED = "mms_auto_download_enabled"
            const val KEY_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED = "mms_auto_download_roaming_enabled"
            const val KEY_MULTI_RECIPIENT_SEND_MODE = "multi_recipient_send_mode"
            const val MODE_GROUP_MMS = "GROUP_MMS"
            const val MODE_MASS_SMS = "MASS_SMS"
            const val DEFAULT_AUTO_DOWNLOAD_MMS = true
            const val DEFAULT_AUTO_DOWNLOAD_MMS_ROAMING = false
            const val DEFAULT_MULTI_RECIPIENT_SEND_MODE = MODE_GROUP_MMS
            const val DEFAULT_GROUP_MMS_ENABLED = true

            fun normalizeMultiRecipientSendMode(raw: String?): String =
                when {
                    raw.equals(MODE_MASS_SMS, ignoreCase = true) -> MODE_MASS_SMS
                    raw.equals(MODE_GROUP_MMS, ignoreCase = true) -> MODE_GROUP_MMS
                    else -> DEFAULT_MULTI_RECIPIENT_SEND_MODE
                }
        }
    }
