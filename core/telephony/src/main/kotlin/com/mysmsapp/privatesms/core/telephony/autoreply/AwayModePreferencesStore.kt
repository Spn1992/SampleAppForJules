package com.mysmsapp.privatesms.core.telephony.autoreply

import android.content.Context
import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.custody.DirectBootGuard
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists Away Mode auto-reply settings, Do Not Reply exclusions, and per-sender cooldown
 * timestamps inside encrypted [AppMetadataDao], avoiding any Room schema migration.
 *
 * Fails closed when credential-encrypted storage is locked during Direct Boot.
 */
@Singleton
@Suppress("TooManyFunctions")
class AwayModePreferencesStore constructor(
    private val appMetadataDao: AppMetadataDao,
    private val isUserUnlocked: () -> Boolean = { true },
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        appMetadataDao: AppMetadataDao,
    ) : this(
        appMetadataDao = appMetadataDao,
        isUserUnlocked = { DirectBootGuard.isUserUnlocked(context) },
    )

    fun observeSettings(): Flow<AwayModeSettings> =
        appMetadataDao
            .observeByKeys(AwayModeMetadataKeys.ALL_SETTING_KEYS)
            .map { rows ->
                if (!isUserUnlockedSafely()) {
                    AwayModeSettings()
                } else {
                    parseSettings(rows.associateBy({ it.metadataKey }, { it.metadataValue }))
                }
            }.catch { throwable ->
                if (throwable is CancellationException) throw throwable
                emit(AwayModeSettings())
            }.distinctUntilChanged()

    suspend fun loadSettings(): AwayModeSettings {
        if (!isUserUnlockedSafely()) return AwayModeSettings()
        val valuesByKey =
            runCatching {
                appMetadataDao
                    .getByKeys(AwayModeMetadataKeys.ALL_SETTING_KEYS)
                    .associateBy({ it.metadataKey }, { it.metadataValue })
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrDefault(emptyMap())
        return parseSettings(valuesByKey)
    }

    suspend fun setEnabled(
        enabled: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        appMetadataDao.upsertValue(
            key = AwayModeMetadataKeys.KEY_ENABLED,
            value = enabled.toString(),
            nowMillis = nowMillis,
        )
    }

    suspend fun deactivateAwayMode(nowMillis: Long = System.currentTimeMillis()) {
        if (!isUserUnlockedSafely()) return
        appMetadataDao.upsertValue(
            key = AwayModeMetadataKeys.KEY_ENABLED,
            value = false.toString(),
            nowMillis = nowMillis,
        )
        appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS)
    }

    suspend fun setActivePreset(
        preset: AwayModePreset,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        appMetadataDao.upsertValue(
            key = AwayModeMetadataKeys.KEY_ACTIVE_PRESET,
            value = preset.storageKey,
            nowMillis = nowMillis,
        )
    }

    suspend fun setPresetMessage(
        preset: AwayModePreset,
        message: String,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        val key = AwayModeMetadataKeys.presetMessageKey(preset)
        val cleaned = message.trim().take(AwayModeSettings.MAX_REPLY_MESSAGE_LENGTH)
        if (cleaned.isEmpty() || cleaned == preset.defaultReplyText) {
            appMetadataDao.deleteByKey(key)
        } else {
            appMetadataDao.upsertValue(
                key = key,
                value = cleaned,
                nowMillis = nowMillis,
            )
        }
    }

    suspend fun setAudienceScope(
        scope: AwayModeAudienceScope,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        appMetadataDao.upsertValue(
            key = AwayModeMetadataKeys.KEY_AUDIENCE_SCOPE,
            value = scope.storageKey,
            nowMillis = nowMillis,
        )
    }

    suspend fun setDoNotReplyExclusions(
        exclusions: List<String>,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        val sanitized = sanitizeExclusionList(exclusions)
        if (sanitized.isEmpty()) {
            appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS)
        } else {
            appMetadataDao.upsertValue(
                key = AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                value = sanitized.joinToString(separator = "\n"),
                nowMillis = nowMillis,
            )
        }
    }

    suspend fun addDoNotReplyExclusion(
        rawAddress: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<String> {
        val normalized = normalizeExclusionEntry(rawAddress) ?: return loadSettings().doNotReplyExclusions
        val updated = (loadSettings().doNotReplyExclusions + normalized).distinct()
        setDoNotReplyExclusions(updated, nowMillis)
        return updated
    }

    suspend fun removeDoNotReplyExclusion(
        entry: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<String> {
        val current = loadSettings().doNotReplyExclusions
        val targetNormalized = normalizeExclusionEntry(entry) ?: entry.trim()
        val updated = current.filterNot { it == entry || it == targetNormalized }
        setDoNotReplyExclusions(updated, nowMillis)
        return updated
    }

    suspend fun setCooldownMinutes(
        minutes: Int,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        val clamped = AwayModeSettings.clampCooldownMinutes(minutes)
        appMetadataDao.upsertValue(
            key = AwayModeMetadataKeys.KEY_COOLDOWN_MINUTES,
            value = clamped.toString(),
            nowMillis = nowMillis,
        )
    }

    suspend fun setPauseWhileRoaming(
        enabled: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        appMetadataDao.upsertValue(
            key = AwayModeMetadataKeys.KEY_PAUSE_WHILE_ROAMING,
            value = enabled.toString(),
            nowMillis = nowMillis,
        )
    }

    suspend fun setCarrierCostAcknowledged(
        acknowledged: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        appMetadataDao.upsertValue(
            key = AwayModeMetadataKeys.KEY_CARRIER_COST_ACKNOWLEDGED,
            value = acknowledged.toString(),
            nowMillis = nowMillis,
        )
    }

    suspend fun setExpiresAtEpochMillis(
        expiresAtEpochMillis: Long?,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        if (expiresAtEpochMillis == null || expiresAtEpochMillis <= 0L) {
            appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS)
        } else {
            appMetadataDao.upsertValue(
                key = AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS,
                value = expiresAtEpochMillis.toString(),
                nowMillis = nowMillis,
            )
        }
    }

    suspend fun setSimEnabled(
        subscriptionId: Int,
        enabled: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        if (subscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID || subscriptionId <= 0) return
        val updatedDisabled = loadSettings().disabledSubscriptionIds.toMutableSet()
        if (enabled) {
            updatedDisabled.remove(subscriptionId)
        } else {
            updatedDisabled.add(subscriptionId)
        }
        if (updatedDisabled.isEmpty()) {
            appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS)
        } else {
            appMetadataDao.upsertValue(
                key = AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS,
                value = updatedDisabled.sorted().joinToString(separator = ","),
                nowMillis = nowMillis,
            )
        }
    }

    suspend fun getLastAutoReplyTimestampMillis(normalizedSender: String): Long? {
        if (!isUserUnlockedSafely() || normalizedSender.isBlank()) return null
        val key = AwayModeMetadataKeys.cooldownTimestampKey(normalizedSender)
        return runCatching {
            appMetadataDao
                .getByKey(key)
                ?.metadataValue
                ?.trim()
                ?.toLongOrNull()
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrNull()
    }

    suspend fun recordAutoReplyTimestampMillis(
        normalizedSender: String,
        sentAtEpochMillis: Long,
    ) {
        if (!isUserUnlockedSafely() || normalizedSender.isBlank()) return
        appMetadataDao.upsertValue(
            key = AwayModeMetadataKeys.cooldownTimestampKey(normalizedSender),
            value = sentAtEpochMillis.toString(),
            nowMillis = sentAtEpochMillis,
        )
    }

    private fun isUserUnlockedSafely(): Boolean = runCatching { isUserUnlocked() }.getOrDefault(false)

    companion object {
        @Suppress("LongMethod")
        internal fun parseSettings(valuesByKey: Map<String, String>): AwayModeSettings {
            val isEnabled = parseBoolean(valuesByKey[AwayModeMetadataKeys.KEY_ENABLED], defaultValue = false)
            val activePreset = AwayModePreset.fromStorageKey(valuesByKey[AwayModeMetadataKeys.KEY_ACTIVE_PRESET])
            val presetMessages =
                AwayModePreset.entries.associateWith { preset ->
                    valuesByKey[AwayModeMetadataKeys.presetMessageKey(preset)]
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: preset.defaultReplyText
                }
            val audienceScope =
                AwayModeAudienceScope.fromStorageKey(valuesByKey[AwayModeMetadataKeys.KEY_AUDIENCE_SCOPE])
            val exclusions =
                valuesByKey[AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS]
                    ?.lineSequence()
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.distinct()
                    ?.toList()
                    .orEmpty()
            val cooldownMinutes =
                valuesByKey[AwayModeMetadataKeys.KEY_COOLDOWN_MINUTES]
                    ?.trim()
                    ?.toIntOrNull()
                    ?.let(AwayModeSettings::clampCooldownMinutes)
                    ?: AwayModeSettings.DEFAULT_COOLDOWN_MINUTES
            val pauseWhileRoaming =
                parseBoolean(
                    valuesByKey[AwayModeMetadataKeys.KEY_PAUSE_WHILE_ROAMING],
                    defaultValue = AwayModeSettings.DEFAULT_PAUSE_WHILE_ROAMING,
                )
            val carrierCostAcknowledged =
                parseBoolean(
                    valuesByKey[AwayModeMetadataKeys.KEY_CARRIER_COST_ACKNOWLEDGED],
                    defaultValue = false,
                )
            val expiresAtEpochMillis =
                valuesByKey[AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS]
                    ?.trim()
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
            val disabledSubIds =
                valuesByKey[AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS]
                    ?.split(',')
                    ?.mapNotNull { token -> token.trim().toIntOrNull()?.takeIf { it > 0 } }
                    ?.toSet()
                    .orEmpty()

            return AwayModeSettings(
                isEnabled = isEnabled,
                activePreset = activePreset,
                presetMessages = presetMessages,
                audienceScope = audienceScope,
                doNotReplyExclusions = exclusions,
                cooldownMinutes = cooldownMinutes,
                pauseWhileRoaming = pauseWhileRoaming,
                carrierCostAcknowledged = carrierCostAcknowledged,
                expiresAtEpochMillis = expiresAtEpochMillis,
                disabledSubscriptionIds = disabledSubIds,
            )
        }

        fun normalizeExclusionEntry(rawAddress: String): String? {
            val trimmed = rawAddress.trim()
            if (trimmed.isEmpty()) return null
            val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
            return normalized.ifBlank { trimmed }
        }

        private fun sanitizeExclusionList(entries: List<String>): List<String> =
            entries
                .mapNotNull(::normalizeExclusionEntry)
                .distinct()

        private fun parseBoolean(
            rawValue: String?,
            defaultValue: Boolean,
        ): Boolean = rawValue?.trim()?.lowercase(Locale.ROOT)?.toBooleanStrictOrNull() ?: defaultValue
    }
}
