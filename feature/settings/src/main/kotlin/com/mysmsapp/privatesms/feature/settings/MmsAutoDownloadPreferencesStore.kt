package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persisted MMS auto-download settings for home and roaming networks.
 */
data class MmsAutoDownloadPreferences(
    val autoDownloadMms: Boolean = MmsAutoDownloadPreferencesStore.DEFAULT_AUTO_DOWNLOAD_MMS,
    val autoDownloadMmsWhenRoaming: Boolean = MmsAutoDownloadPreferencesStore.DEFAULT_AUTO_DOWNLOAD_MMS_ROAMING,
)

/**
 * Persists user preferences for automatic MMS download (home and roaming) inside encrypted
 * [AppMetadataDao]. Home auto-download defaults to `true`, while roaming auto-download
 * defaults to `false` to prevent unexpected carrier charges.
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
            ) { homeEntity, roamingEntity ->
                MmsAutoDownloadPreferences(
                    autoDownloadMms =
                        homeEntity?.metadataValue?.toBooleanStrictOrNull() ?: DEFAULT_AUTO_DOWNLOAD_MMS,
                    autoDownloadMmsWhenRoaming =
                        roamingEntity?.metadataValue?.toBooleanStrictOrNull() ?: DEFAULT_AUTO_DOWNLOAD_MMS_ROAMING,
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
            return MmsAutoDownloadPreferences(
                autoDownloadMms = home,
                autoDownloadMmsWhenRoaming = roaming,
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

        private suspend fun upsertBoolean(
            key: String,
            value: Boolean,
            nowMillis: Long,
        ) {
            val existing = appMetadataDao.getByKey(key)
            appMetadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = key,
                    metadataValue = value.toString(),
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
        }

        companion object {
            const val KEY_MMS_AUTO_DOWNLOAD_ENABLED = "mms_auto_download_enabled"
            const val KEY_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED = "mms_auto_download_roaming_enabled"
            const val DEFAULT_AUTO_DOWNLOAD_MMS = true
            const val DEFAULT_AUTO_DOWNLOAD_MMS_ROAMING = false
        }
    }
