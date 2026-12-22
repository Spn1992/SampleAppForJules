package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeContract
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
            appMetadataDao
                .observeByKeys(ALL_KEYS)
                .map(::parsePreferences)
                .distinctUntilChanged()

        suspend fun getPreferences(): MmsAutoDownloadPreferences = parsePreferences(appMetadataDao.getByKeys(ALL_KEYS))

        private fun parsePreferences(entities: List<AppMetadataEntity>): MmsAutoDownloadPreferences {
            val valuesByKey = entities.associateBy({ it.metadataKey }, { it.metadataValue })
            return MmsAutoDownloadPreferences(
                autoDownloadMms =
                    valuesByKey[KEY_MMS_AUTO_DOWNLOAD_ENABLED]?.toBooleanStrictOrNull() ?: DEFAULT_AUTO_DOWNLOAD_MMS,
                autoDownloadMmsWhenRoaming =
                    valuesByKey[KEY_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED]?.toBooleanStrictOrNull()
                        ?: DEFAULT_AUTO_DOWNLOAD_MMS_ROAMING,
                defaultMultiRecipientSendMode =
                    normalizeMultiRecipientSendMode(valuesByKey[KEY_MULTI_RECIPIENT_SEND_MODE]),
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
            const val KEY_MULTI_RECIPIENT_SEND_MODE = OutgoingSendModeContract.KEY_MULTI_RECIPIENT_SEND_MODE
            private val ALL_KEYS: List<String> =
                listOf(
                    KEY_MMS_AUTO_DOWNLOAD_ENABLED,
                    KEY_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED,
                    KEY_MULTI_RECIPIENT_SEND_MODE,
                )
            const val MODE_GROUP_MMS = OutgoingSendModeContract.MULTI_RECIPIENT_MODE_GROUP_MMS
            const val MODE_MASS_SMS = OutgoingSendModeContract.MULTI_RECIPIENT_MODE_MASS_SMS
            const val DEFAULT_AUTO_DOWNLOAD_MMS = true
            const val DEFAULT_AUTO_DOWNLOAD_MMS_ROAMING = false
            const val DEFAULT_MULTI_RECIPIENT_SEND_MODE = OutgoingSendModeContract.DEFAULT_MULTI_RECIPIENT_SEND_MODE
            const val DEFAULT_GROUP_MMS_ENABLED = true

            fun normalizeMultiRecipientSendMode(raw: String?): String =
                OutgoingSendModeContract.normalizeMultiRecipientSendModeStorageValue(raw)
        }
    }
