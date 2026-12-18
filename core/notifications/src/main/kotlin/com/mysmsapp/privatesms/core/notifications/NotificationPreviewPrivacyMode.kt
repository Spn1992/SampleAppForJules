package com.mysmsapp.privatesms.core.notifications

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Singleton

/**
 * User-configurable notification preview sensitivity mode for unlocked devices.
 *
 * Whole-App Lock (`VaultAuthSessionManager.isWholeAppLocked()`) always takes higher precedence
 * and forces full redaction regardless of this preference.
 */
enum class NotificationPreviewPrivacyMode {
    /** Show sender and full message preview when unlocked (lock screen remains redacted). */
    SHOW_FULL_PREVIEWS,

    /**
     * Default privacy-preserving mode: show sender and message context, but mask extracted
     * one-time verification codes in notification preview text and MessagingStyle history.
     */
    HIDE_OTP_CODES,

    /**
     * Strictest unlocked mode: hide sender identity, message content, MessagingStyle history,
     * inline reply/smart replies, and OTP quick actions, matching locked-device redaction.
     */
    HIDE_SENDER_AND_CONTENT,
    ;

    companion object {
        val DEFAULT: NotificationPreviewPrivacyMode = HIDE_OTP_CODES

        fun fromPersistedValue(raw: String?): NotificationPreviewPrivacyMode {
            val normalized = raw?.trim()?.uppercase()
            return entries.firstOrNull { it.name == normalized } ?: DEFAULT
        }
    }
}

/**
 * Encrypted preference store for [NotificationPreviewPrivacyMode], persisted inside the
 * SQLCipher-encrypted [AppMetadataDao].
 */
interface NotificationPreviewPreferencesStore {
    fun observeMode(): Flow<NotificationPreviewPrivacyMode>

    suspend fun getMode(): NotificationPreviewPrivacyMode

    suspend fun setMode(mode: NotificationPreviewPrivacyMode)
}

@Singleton
class AppMetadataNotificationPreviewPreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) : NotificationPreviewPreferencesStore {
        override fun observeMode(): Flow<NotificationPreviewPrivacyMode> =
            appMetadataDao
                .observeByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE)
                .map { entity -> NotificationPreviewPrivacyMode.fromPersistedValue(entity?.metadataValue) }
                .distinctUntilChanged()

        override suspend fun getMode(): NotificationPreviewPrivacyMode {
            val entity = appMetadataDao.getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE)
            return NotificationPreviewPrivacyMode.fromPersistedValue(entity?.metadataValue)
        }

        override suspend fun setMode(mode: NotificationPreviewPrivacyMode) {
            val now = System.currentTimeMillis()
            val existing = appMetadataDao.getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE)
            appMetadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                    metadataValue = mode.name,
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: now,
                    updatedAtEpochMillis = now,
                ),
            )
        }
    }

internal object NotificationPreviewPrivacyModeResolver {
    private const val OTP_MASK_PLACEHOLDER = "••••••"

    fun resolve(
        preferencesStore: NotificationPreviewPreferencesStore?,
        stores: NotificationRoutingStores?,
    ): NotificationPreviewPrivacyMode {
        if (preferencesStore != null) {
            return runCatching {
                runBlocking(Dispatchers.IO) {
                    preferencesStore.getMode()
                }
            }.getOrElse { NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT }
        }
        val dao = stores?.appMetadataDaoOrNull() ?: return NotificationPreviewPrivacyMode.DEFAULT
        return runCatching {
            runBlocking(Dispatchers.IO) {
                val raw =
                    dao
                        .getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE)
                        ?.metadataValue
                NotificationPreviewPrivacyMode.fromPersistedValue(raw)
            }
        }.getOrElse { NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT }
    }

    fun maskOtpCodeInText(
        text: String,
        otpCode: String?,
        mask: String = OTP_MASK_PLACEHOLDER,
    ): String {
        val code = otpCode?.trim().orEmpty()
        if (code.isEmpty() || text.isEmpty()) return text
        val boundedRegex = Regex("(?<![A-Za-z0-9])${Regex.escape(code)}(?![A-Za-z0-9])")
        if (boundedRegex.containsMatchIn(text)) {
            return boundedRegex.replace(text, mask)
        }
        if (text.contains(code)) {
            return text.replace(code, mask)
        }
        val flexiblePattern =
            code.map { Regex.escape(it.toString()) }.joinToString(separator = "[\\s-]?")
        val boundedFlexibleRegex = Regex("(?<![A-Za-z0-9])$flexiblePattern(?![A-Za-z0-9])")
        if (boundedFlexibleRegex.containsMatchIn(text)) {
            return boundedFlexibleRegex.replace(text, mask)
        }
        val regex = Regex(flexiblePattern)
        return if (regex.containsMatchIn(text)) {
            regex.replace(text, mask)
        } else {
            text
        }
    }
}
