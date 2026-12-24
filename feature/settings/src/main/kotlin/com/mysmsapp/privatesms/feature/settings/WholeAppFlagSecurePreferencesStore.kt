package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists whole-app `FLAG_SECURE` screenshot/screen-recording protection preference and
 * root/tamper warning dismissal state inside encrypted [AppMetadataDao].
 *
 * `MainActivity` or any host observer can observe [observeWholeAppFlagSecureEnabled] without
 * requiring changes to `:core:database`.
 */
@Singleton
@Suppress("TooManyFunctions")
class WholeAppFlagSecurePreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observeWholeAppFlagSecureEnabled(): Flow<Boolean> =
            appMetadataDao
                .observeByKey(KEY_WHOLE_APP_FLAG_SECURE_ENABLED)
                .map { entity ->
                    entity?.metadataValue?.toBooleanStrictOrNull() ?: DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED
                }.distinctUntilChanged()

        suspend fun getExplicitWholeAppFlagSecureEnabled(): Boolean? =
            appMetadataDao
                .getByKey(KEY_WHOLE_APP_FLAG_SECURE_ENABLED)
                ?.metadataValue
                ?.toBooleanStrictOrNull()

        suspend fun isWholeAppFlagSecureEnabled(): Boolean =
            appMetadataDao
                .getByKey(KEY_WHOLE_APP_FLAG_SECURE_ENABLED)
                ?.metadataValue
                ?.toBooleanStrictOrNull()
                ?: DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED

        suspend fun setWholeAppFlagSecureEnabled(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_WHOLE_APP_FLAG_SECURE_ENABLED,
                value = enabled.toString(),
                nowMillis = nowMillis,
            )
        }

        fun observeRootWarningDismissed(): Flow<Boolean> =
            appMetadataDao
                .observeByKey(KEY_ROOT_WARNING_DISMISSED)
                .map { entity ->
                    entity?.metadataValue?.toBooleanStrictOrNull() ?: false
                }.distinctUntilChanged()

        suspend fun isRootWarningDismissed(): Boolean =
            appMetadataDao
                .getByKey(KEY_ROOT_WARNING_DISMISSED)
                ?.metadataValue
                ?.toBooleanStrictOrNull()
                ?: false

        suspend fun setRootWarningDismissed(
            dismissed: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_ROOT_WARNING_DISMISSED,
                value = dismissed.toString(),
                nowMillis = nowMillis,
            )
        }

        fun observeIncognitoKeyboardEnabled(): Flow<Boolean> =
            appMetadataDao
                .observeByKey(KEY_INCOGNITO_KEYBOARD_ENABLED)
                .map { entity ->
                    entity?.metadataValue?.toBooleanStrictOrNull() ?: DEFAULT_INCOGNITO_KEYBOARD_ENABLED
                }.distinctUntilChanged()

        suspend fun getExplicitIncognitoKeyboardEnabled(): Boolean? =
            appMetadataDao
                .getByKey(KEY_INCOGNITO_KEYBOARD_ENABLED)
                ?.metadataValue
                ?.toBooleanStrictOrNull()

        suspend fun isIncognitoKeyboardEnabled(): Boolean =
            appMetadataDao
                .getByKey(KEY_INCOGNITO_KEYBOARD_ENABLED)
                ?.metadataValue
                ?.toBooleanStrictOrNull()
                ?: DEFAULT_INCOGNITO_KEYBOARD_ENABLED

        suspend fun setIncognitoKeyboardEnabled(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_INCOGNITO_KEYBOARD_ENABLED,
                value = enabled.toString(),
                nowMillis = nowMillis,
            )
        }

        companion object {
            const val KEY_WHOLE_APP_FLAG_SECURE_ENABLED = "whole_app_flag_secure_enabled"
            const val KEY_ROOT_WARNING_DISMISSED = "root_tamper_warning_dismissed"
            const val KEY_INCOGNITO_KEYBOARD_ENABLED = "incognito_keyboard_enabled"
            const val DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED = false
            const val DEFAULT_INCOGNITO_KEYBOARD_ENABLED = false
        }
    }
