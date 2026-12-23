package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.RetentionPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists the user's preferred initial inbox tab inside encrypted `AppMetadataDao`.
 * Defaults to [InboxFilterTab.ALL_MESSAGES] so every message remains immediately reachable.
 */
@Singleton
class DefaultInboxTabPreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observeDefaultTab(): Flow<InboxFilterTab> =
            appMetadataDao
                .observeByKey(KEY_DEFAULT_INBOX_TAB)
                .map { entity ->
                    InboxFilterTab.fromStorageName(
                        raw = entity?.metadataValue,
                        defaultValue = InboxFilterTab.ALL_MESSAGES,
                    )
                }.distinctUntilChanged()

        suspend fun setDefaultTab(
            tab: InboxFilterTab,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_DEFAULT_INBOX_TAB,
                value = tab.name,
                nowMillis = nowMillis,
            )
        }

        companion object {
            const val KEY_DEFAULT_INBOX_TAB = "default_inbox_tab"
        }
    }

/**
 * Persists opt-in auto-delete retention windows for OTP, Promotions, Blocked, and Spam buckets
 * inside encrypted `AppMetadataDao` (`SPEC.md` Sections 4.4 & 4.9).
 *
 * Every bucket defaults strictly to OFF until the user explicitly enables it.
 */
@Singleton
class RetentionPreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observePreferences(): Flow<RetentionPreferences> =
            appMetadataDao
                .observeByKeys(ALL_KEYS)
                .map(::parsePreferences)
                .distinctUntilChanged()

        suspend fun getPreferences(): RetentionPreferences = parsePreferences(appMetadataDao.getByKeys(ALL_KEYS))

        private fun parsePreferences(entities: List<AppMetadataEntity>): RetentionPreferences {
            val valuesByKey = entities.associateBy({ it.metadataKey }, { it.metadataValue })
            val keepUnread =
                valuesByKey[KEY_RETENTION_KEEP_UNREAD]
                    ?.trim()
                    ?.lowercase()
                    ?.toBooleanStrictOrNull()
                    ?: true
            return RetentionPreferences(
                otp = OtpRetentionWindow.fromStorageValue(valuesByKey[KEY_RETENTION_OTP]),
                promotions = FolderRetentionWindow.fromStorageValue(valuesByKey[KEY_RETENTION_PROMOTIONS]),
                blocked = FolderRetentionWindow.fromStorageValue(valuesByKey[KEY_RETENTION_BLOCKED]),
                spam = FolderRetentionWindow.fromStorageValue(valuesByKey[KEY_RETENTION_SPAM]),
                keepUnread = keepUnread,
                recycleBin = RecycleBinRetentionWindow.fromStorageValue(valuesByKey[KEY_RETENTION_RECYCLE_BIN]),
            )
        }

        suspend fun setOtpRetention(
            window: OtpRetentionWindow,
            nowMillis: Long = System.currentTimeMillis(),
        ) = appMetadataDao.upsertValue(
            key = KEY_RETENTION_OTP,
            value = window.name,
            nowMillis = nowMillis,
        )

        suspend fun setPromotionsRetention(
            window: FolderRetentionWindow,
            nowMillis: Long = System.currentTimeMillis(),
        ) = appMetadataDao.upsertValue(
            key = KEY_RETENTION_PROMOTIONS,
            value = window.name,
            nowMillis = nowMillis,
        )

        suspend fun setBlockedRetention(
            window: FolderRetentionWindow,
            nowMillis: Long = System.currentTimeMillis(),
        ) = appMetadataDao.upsertValue(
            key = KEY_RETENTION_BLOCKED,
            value = window.name,
            nowMillis = nowMillis,
        )

        suspend fun setSpamRetention(
            window: FolderRetentionWindow,
            nowMillis: Long = System.currentTimeMillis(),
        ) = appMetadataDao.upsertValue(
            key = KEY_RETENTION_SPAM,
            value = window.name,
            nowMillis = nowMillis,
        )

        suspend fun setKeepUnread(
            keepUnread: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) = appMetadataDao.upsertValue(
            key = KEY_RETENTION_KEEP_UNREAD,
            value = keepUnread.toString(),
            nowMillis = nowMillis,
        )

        suspend fun setRecycleBinRetention(
            window: RecycleBinRetentionWindow,
            nowMillis: Long = System.currentTimeMillis(),
        ) = appMetadataDao.upsertValue(
            key = KEY_RETENTION_RECYCLE_BIN,
            value = window.name,
            nowMillis = nowMillis,
        )

        companion object {
            const val KEY_RETENTION_OTP = "retention_otp_window"
            const val KEY_RETENTION_PROMOTIONS = "retention_promotions_window"
            const val KEY_RETENTION_BLOCKED = "retention_blocked_window"
            const val KEY_RETENTION_SPAM = "retention_spam_window"
            const val KEY_RETENTION_KEEP_UNREAD = "retention_keep_unread"
            const val KEY_RETENTION_RECYCLE_BIN = "retention_recycle_bin_window"
            private val ALL_KEYS =
                listOf(
                    KEY_RETENTION_OTP,
                    KEY_RETENTION_PROMOTIONS,
                    KEY_RETENTION_BLOCKED,
                    KEY_RETENTION_SPAM,
                    KEY_RETENTION_KEEP_UNREAD,
                    KEY_RETENTION_RECYCLE_BIN,
                )
        }
    }

/**
 * Persists the user's default preference for hiding Passbook balances on open inside encrypted
 * `AppMetadataDao`. Defaults to `false` until explicitly enabled.
 */
@Singleton
class PassbookPrivacyPreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observeHideBalancesDefault(): Flow<Boolean> =
            appMetadataDao
                .observeByKey(KEY_PASSBOOK_HIDE_BALANCES_DEFAULT)
                .map { entity ->
                    entity
                        ?.metadataValue
                        ?.trim()
                        ?.lowercase()
                        ?.toBooleanStrictOrNull() ?: false
                }.distinctUntilChanged()

        suspend fun getHideBalancesDefault(): Boolean =
            appMetadataDao
                .getByKey(KEY_PASSBOOK_HIDE_BALANCES_DEFAULT)
                ?.metadataValue
                ?.trim()
                ?.lowercase()
                ?.toBooleanStrictOrNull()
                ?: false

        suspend fun setHideBalancesDefault(
            enabled: Boolean,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_PASSBOOK_HIDE_BALANCES_DEFAULT,
                value = enabled.toString(),
                nowMillis = nowMillis,
            )
        }

        companion object {
            const val KEY_PASSBOOK_HIDE_BALANCES_DEFAULT = "passbook_hide_balances_default"
        }
    }
