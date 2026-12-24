package com.mysmsapp.privatesms.core.notifications

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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

        fun resolveEffectiveMode(
            persistedModeRaw: String?,
            hideSensitivePreviewsRaw: String?,
        ): NotificationPreviewPrivacyMode {
            if (hideSensitivePreviewsRaw?.trim()?.equals("true", ignoreCase = true) == true) {
                return HIDE_SENDER_AND_CONTENT
            }
            return fromPersistedValue(persistedModeRaw)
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
            combine(
                appMetadataDao.observeByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE),
                appMetadataDao.observeByKey(NotificationActionContract.METADATA_KEY_HIDE_NOTIFICATION_PREVIEWS),
            ) { modeEntity, hideEntity ->
                NotificationPreviewPrivacyMode.resolveEffectiveMode(
                    persistedModeRaw = modeEntity?.metadataValue,
                    hideSensitivePreviewsRaw = hideEntity?.metadataValue,
                )
            }.distinctUntilChanged()

        override suspend fun getMode(): NotificationPreviewPrivacyMode {
            val valuesByKey =
                appMetadataDao
                    .getByKeys(PREVIEW_PRIVACY_METADATA_KEYS)
                    .associateBy({ it.metadataKey }, { it.metadataValue })
            return NotificationPreviewPrivacyMode.resolveEffectiveMode(
                persistedModeRaw = valuesByKey[NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE],
                hideSensitivePreviewsRaw = valuesByKey[NotificationActionContract.METADATA_KEY_HIDE_NOTIFICATION_PREVIEWS],
            )
        }

        override suspend fun setMode(mode: NotificationPreviewPrivacyMode) {
            val nowMillis = System.currentTimeMillis()
            appMetadataDao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = mode.name,
                nowMillis = nowMillis,
            )
            if (mode != NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT) {
                val hideEntity = appMetadataDao.getByKey(NotificationActionContract.METADATA_KEY_HIDE_NOTIFICATION_PREVIEWS)
                if (hideEntity?.metadataValue?.trim()?.equals("true", ignoreCase = true) == true) {
                    appMetadataDao.upsertValue(
                        key = NotificationActionContract.METADATA_KEY_HIDE_NOTIFICATION_PREVIEWS,
                        value = "false",
                        nowMillis = nowMillis,
                    )
                }
            }
        }

        private companion object {
            val PREVIEW_PRIVACY_METADATA_KEYS =
                listOf(
                    NotificationActionContract.METADATA_KEY_HIDE_NOTIFICATION_PREVIEWS,
                    NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                )
        }
    }

internal object NotificationPreviewPrivacyModeResolver {
    private const val OTP_MASK_PLACEHOLDER = "••••••"

    suspend fun resolveSuspend(
        preferencesStore: NotificationPreviewPreferencesStore?,
        stores: NotificationRoutingStores?,
    ): NotificationPreviewPrivacyMode {
        if (preferencesStore != null) {
            return runCatching {
                preferencesStore.getMode()
            }.getOrElse { throwable ->
                if (throwable is CancellationException) throw throwable
                NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT
            }
        }
        val dao = stores?.appMetadataDaoOrNull() ?: return NotificationPreviewPrivacyMode.DEFAULT
        return runCatching {
            val hideRaw =
                dao
                    .getByKey(NotificationActionContract.METADATA_KEY_HIDE_NOTIFICATION_PREVIEWS)
                    ?.metadataValue
            if (hideRaw?.trim()?.equals("true", ignoreCase = true) == true) {
                return@runCatching NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT
            }
            val raw =
                dao
                    .getByKey(NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE)
                    ?.metadataValue
            NotificationPreviewPrivacyMode.fromPersistedValue(raw)
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT
        }
    }

    fun maskOtpCodeInText(
        text: String,
        otpCode: String?,
        mask: String = OTP_MASK_PLACEHOLDER,
    ): String {
        val code = otpCode?.trim().orEmpty()
        if (code.isEmpty() || text.isEmpty()) return text
        replaceBoundedExact(text, code, mask)?.let { return it }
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

    private fun replaceBoundedExact(
        text: String,
        code: String,
        mask: String,
    ): String? {
        var searchIndex = 0
        var lastCopiedIndex = 0
        var sb: StringBuilder? = null
        val codeLength = code.length
        val textLength = text.length

        while (searchIndex <= textLength - codeLength) {
            val matchIndex = text.indexOf(code, searchIndex)
            if (matchIndex < 0) break
            val endIndex = matchIndex + codeLength
            val boundedLeft = matchIndex == 0 || !text[matchIndex - 1].isAsciiAlphanumeric()
            val boundedRight = endIndex == textLength || !text[endIndex].isAsciiAlphanumeric()
            if (boundedLeft && boundedRight) {
                val builder = sb ?: StringBuilder(textLength).also { sb = it }
                builder.append(text, lastCopiedIndex, matchIndex)
                builder.append(mask)
                lastCopiedIndex = endIndex
                searchIndex = endIndex
            } else {
                searchIndex = matchIndex + 1
            }
        }

        val builder = sb ?: return null
        builder.append(text, lastCopiedIndex, textLength)
        return builder.toString()
    }

    private fun Char.isAsciiAlphanumeric(): Boolean = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9'
}

/**
 * Extracts any one-time verification code from [text] and masks it with a redaction placeholder.
 * Returns [text] unchanged when [text] is blank or contains no detectable OTP code.
 */
fun maskOtpCodesInPreviewText(text: String): String {
    if (text.isBlank()) return text
    val otpCode = NotificationChannelRouter.extractOtpCode(text) ?: return text
    return NotificationPreviewPrivacyModeResolver.maskOtpCodeInText(text = text, otpCode = otpCode)
}
