package com.mysmsapp.privatesms.core.notifications

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/**
 * User-configurable opt-in discreet Vault notification settings.
 *
 * Defaults to OFF (`enabled = false`) with blank custom label (which falls back to neutral
 * localized copy). Persisted exclusively in SQLCipher-encrypted [AppMetadataDao].
 */
data class DiscreetVaultNotificationPreferences(
    val enabled: Boolean = false,
    val customLabel: String = "",
)

/**
 * Sanitizes optional user-provided neutral labels for discreet Vault notifications:
 * strips ISO control/format characters, collapses whitespace, trims, and enforces a short
 * maximum length, falling back to neutral default copy when blank.
 */
object DiscreetVaultNotificationLabelSanitizer {
    const val MAX_LABEL_LENGTH = 48
    private val MULTI_WHITESPACE_REGEX = Regex("\\s+")

    fun sanitize(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val cleaned =
            buildString(raw.length) {
                for (ch in raw) {
                    when {
                        ch == '\n' || ch == '\r' || ch == '\t' -> append(' ')
                        Character.isISOControl(ch) -> Unit
                        Character.getType(ch) == Character.FORMAT.toInt() -> Unit
                        else -> append(ch)
                    }
                }
            }
        val collapsed = MULTI_WHITESPACE_REGEX.replace(cleaned, " ").trim()
        return if (collapsed.length > MAX_LABEL_LENGTH) {
            collapsed.substring(0, MAX_LABEL_LENGTH).trimEnd()
        } else {
            collapsed
        }
    }

    fun resolveDisplayLabel(
        raw: String?,
        defaultLabel: String,
    ): String = sanitize(raw).ifBlank { defaultLabel }
}

/**
 * Encrypted preference store for discreet Vault notifications, persisted exclusively in
 * SQLCipher-encrypted [AppMetadataDao]. Never uses cleartext SharedPreferences.
 */
interface DiscreetVaultNotificationPreferencesStore {
    fun observePreferences(): Flow<DiscreetVaultNotificationPreferences>

    suspend fun getPreferences(): DiscreetVaultNotificationPreferences

    suspend fun setEnabled(enabled: Boolean)

    suspend fun setCustomLabel(label: String?)
}

@Singleton
class AppMetadataDiscreetVaultNotificationPreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) : DiscreetVaultNotificationPreferencesStore {
        override fun observePreferences(): Flow<DiscreetVaultNotificationPreferences> =
            combine(
                appMetadataDao.observeByKey(
                    NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATIONS_ENABLED,
                ),
                appMetadataDao.observeByKey(
                    NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATION_LABEL,
                ),
            ) { enabledEntity, labelEntity ->
                DiscreetVaultNotificationPreferences(
                    enabled = parseEnabledFlag(enabledEntity?.metadataValue),
                    customLabel = DiscreetVaultNotificationLabelSanitizer.sanitize(labelEntity?.metadataValue),
                )
            }.distinctUntilChanged()

        override suspend fun getPreferences(): DiscreetVaultNotificationPreferences {
            val enabledRaw =
                appMetadataDao
                    .getByKey(NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATIONS_ENABLED)
                    ?.metadataValue
            val labelRaw =
                appMetadataDao
                    .getByKey(NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATION_LABEL)
                    ?.metadataValue
            return DiscreetVaultNotificationPreferences(
                enabled = parseEnabledFlag(enabledRaw),
                customLabel = DiscreetVaultNotificationLabelSanitizer.sanitize(labelRaw),
            )
        }

        override suspend fun setEnabled(enabled: Boolean) {
            appMetadataDao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATIONS_ENABLED,
                value = enabled.toString(),
                nowMillis = System.currentTimeMillis(),
            )
        }

        override suspend fun setCustomLabel(label: String?) {
            val sanitized = DiscreetVaultNotificationLabelSanitizer.sanitize(label)
            if (sanitized.isEmpty()) {
                appMetadataDao.deleteByKey(
                    NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATION_LABEL,
                )
            } else {
                appMetadataDao.upsertValue(
                    key = NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATION_LABEL,
                    value = sanitized,
                    nowMillis = System.currentTimeMillis(),
                )
            }
        }

        internal companion object {
            fun parseEnabledFlag(raw: String?): Boolean = raw?.trim()?.equals("true", ignoreCase = true) == true
        }
    }

internal object DiscreetVaultNotificationPreferencesResolver {
    suspend fun resolveSuspend(
        preferencesStore: DiscreetVaultNotificationPreferencesStore?,
        stores: NotificationRoutingStores?,
    ): DiscreetVaultNotificationPreferences {
        if (preferencesStore != null) {
            return runCatching {
                preferencesStore.getPreferences()
            }.getOrElse { throwable ->
                if (throwable is CancellationException) throw throwable
                DiscreetVaultNotificationPreferences(enabled = false, customLabel = "")
            }
        }
        val dao = stores?.appMetadataDaoOrNull() ?: return DiscreetVaultNotificationPreferences()
        return runCatching {
            val enabledRaw =
                dao
                    .getByKey(NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATIONS_ENABLED)
                    ?.metadataValue
            val labelRaw =
                dao
                    .getByKey(NotificationActionContract.METADATA_KEY_DISCREET_VAULT_NOTIFICATION_LABEL)
                    ?.metadataValue
            DiscreetVaultNotificationPreferences(
                enabled = AppMetadataDiscreetVaultNotificationPreferencesStore.parseEnabledFlag(enabledRaw),
                customLabel = DiscreetVaultNotificationLabelSanitizer.sanitize(labelRaw),
            )
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            DiscreetVaultNotificationPreferences(enabled = false, customLabel = "")
        }
    }
}
