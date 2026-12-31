package com.mysmsapp.privatesms.core.telephony.autoreply

import android.content.Context
import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.custody.DirectBootGuard
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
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
class AwayModePreferencesStore private constructor(
    private val appMetadataDao: AppMetadataDao,
    private val isUserUnlocked: () -> Boolean,
    private val settingsParser: (Map<String, String>) -> AwayModeSettings,
    observerDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val replyLogMutex = Mutex()
    private val settingsCache =
        AwayModeSettingsCache(
            appMetadataDao = appMetadataDao,
            isUserUnlocked = ::isUserUnlockedSafely,
            settingsParser = settingsParser,
            observerDispatcher = observerDispatcher,
        )

    constructor(
        appMetadataDao: AppMetadataDao,
        isUserUnlocked: () -> Boolean = { true },
        observerDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        appMetadataDao = appMetadataDao,
        isUserUnlocked = isUserUnlocked,
        settingsParser = Companion::parseSettings,
        observerDispatcher = observerDispatcher,
    )

    @Inject
    constructor(
        @ApplicationContext context: Context,
        appMetadataDao: AppMetadataDao,
    ) : this(
        appMetadataDao = appMetadataDao,
        isUserUnlocked = { DirectBootGuard.isUserUnlocked(context) },
        settingsParser = Companion::parseSettings,
    )

    internal constructor(
        appMetadataDao: AppMetadataDao,
        isUserUnlocked: () -> Boolean = { true },
        settingsParser: (Map<String, String>) -> AwayModeSettings,
        @Suppress("UNUSED_PARAMETER") parserTestMarker: Int = 0,
        observerDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        appMetadataDao = appMetadataDao,
        isUserUnlocked = isUserUnlocked,
        settingsParser = settingsParser,
        observerDispatcher = observerDispatcher,
    )

    fun observeSettings(): Flow<AwayModeSettings> =
        appMetadataDao
            .observeByKeys(AwayModeMetadataKeys.ALL_SETTING_KEYS)
            .map { rows ->
                if (!isUserUnlockedSafely()) {
                    AwayModeSettings()
                } else {
                    settingsParser(rows.associateBy({ it.metadataKey }, { it.metadataValue }))
                }
            }.catch { throwable ->
                if (throwable is CancellationException) throw throwable
                emit(AwayModeSettings())
            }.distinctUntilChanged()

    suspend fun loadSettings(): AwayModeSettings {
        if (!isUserUnlockedSafely()) return AwayModeSettings()
        return settingsCache.getOrLoad()
    }

    internal fun clearSettingsCache() {
        settingsCache.clear()
    }

    suspend fun setEnabled(
        enabled: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        try {
            appMetadataDao.upsertValue(
                key = AwayModeMetadataKeys.KEY_ENABLED,
                value = enabled.toString(),
                nowMillis = nowMillis,
            )
        } finally {
            settingsCache.clear()
        }
    }

    suspend fun deactivateAwayMode(nowMillis: Long = System.currentTimeMillis()) {
        if (!isUserUnlockedSafely()) return
        try {
            appMetadataDao.upsertValue(
                key = AwayModeMetadataKeys.KEY_ENABLED,
                value = false.toString(),
                nowMillis = nowMillis,
            )
            appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS)
        } finally {
            settingsCache.clear()
        }
    }

    suspend fun pauseCurrentScheduledWindowOrDeactivate(
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ) {
        if (!isUserUnlockedSafely()) return
        val current = loadSettings()
        if (current.isEnabled) {
            deactivateAwayMode(nowMillis)
        }
        val activeSchedule = current.findMatchingScheduleRule(nowMillis, zoneId)
        val windowEndsAt = activeSchedule?.currentWindowEndEpochMillis(nowMillis, zoneId)
        if (windowEndsAt != null && windowEndsAt > nowMillis) {
            setSchedulePausedUntilEpochMillis(windowEndsAt, nowMillis)
        }
    }

    suspend fun setScheduleRules(
        rules: List<AwayModeScheduleRule>,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        val sanitized = sanitizeScheduleRules(rules)
        try {
            if (sanitized.isEmpty()) {
                appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_SCHEDULE_RULES)
            } else {
                appMetadataDao.upsertValue(
                    key = AwayModeMetadataKeys.KEY_SCHEDULE_RULES,
                    value = encodeScheduleRules(sanitized),
                    nowMillis = nowMillis,
                )
            }
        } finally {
            settingsCache.clear()
        }
    }

    suspend fun upsertScheduleRule(
        rule: AwayModeScheduleRule,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<AwayModeScheduleRule> {
        if (!isUserUnlockedSafely()) return emptyList()
        val sanitizedRule = sanitizeScheduleRule(rule) ?: return loadSettings().scheduleRules
        val current = loadSettings().scheduleRules
        val existingIndex = current.indexOfFirst { it.id == sanitizedRule.id }
        val updated =
            if (existingIndex >= 0) {
                current.toMutableList().apply { set(existingIndex, sanitizedRule) }
            } else if (current.size < AwayModeSettings.MAX_SCHEDULE_RULES) {
                current + sanitizedRule
            } else {
                current
            }
        setScheduleRules(updated, nowMillis)
        if (sanitizedRule.enabled) {
            setSchedulePausedUntilEpochMillis(null, nowMillis)
        }
        return updated
    }

    suspend fun deleteScheduleRule(
        ruleId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<AwayModeScheduleRule> {
        if (!isUserUnlockedSafely()) return emptyList()
        val updated = loadSettings().scheduleRules.filterNot { it.id == ruleId }
        setScheduleRules(updated, nowMillis)
        return updated
    }

    suspend fun restoreScheduleRule(
        rule: AwayModeScheduleRule,
        index: Int = Int.MAX_VALUE,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<AwayModeScheduleRule> {
        if (!isUserUnlockedSafely()) return emptyList()
        val sanitizedRule = sanitizeScheduleRule(rule) ?: return loadSettings().scheduleRules
        val current = loadSettings().scheduleRules
        val withoutExisting = current.filterNot { it.id == sanitizedRule.id }
        if (withoutExisting.size >= AwayModeSettings.MAX_SCHEDULE_RULES) return current
        val targetIndex = index.coerceIn(0, withoutExisting.size)
        val updated =
            withoutExisting.toMutableList().apply {
                add(targetIndex, sanitizedRule)
            }
        setScheduleRules(updated, nowMillis)
        return updated
    }

    suspend fun setScheduleRuleEnabled(
        ruleId: String,
        enabled: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<AwayModeScheduleRule> {
        if (!isUserUnlockedSafely()) return emptyList()
        val updated =
            loadSettings().scheduleRules.map { rule ->
                if (rule.id == ruleId) rule.copy(enabled = enabled) else rule
            }
        setScheduleRules(updated, nowMillis)
        if (enabled) {
            setSchedulePausedUntilEpochMillis(null, nowMillis)
        }
        return updated
    }

    suspend fun setSchedulePausedUntilEpochMillis(
        pausedUntilEpochMillis: Long?,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        try {
            if (pausedUntilEpochMillis == null || pausedUntilEpochMillis <= 0L) {
                appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_SCHEDULE_PAUSED_UNTIL_EPOCH_MS)
            } else {
                appMetadataDao.upsertValue(
                    key = AwayModeMetadataKeys.KEY_SCHEDULE_PAUSED_UNTIL_EPOCH_MS,
                    value = pausedUntilEpochMillis.toString(),
                    nowMillis = nowMillis,
                )
            }
        } finally {
            settingsCache.clear()
        }
    }

    suspend fun setActivePreset(
        preset: AwayModePreset,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        try {
            appMetadataDao.upsertValue(
                key = AwayModeMetadataKeys.KEY_ACTIVE_PRESET,
                value = preset.storageKey,
                nowMillis = nowMillis,
            )
        } finally {
            settingsCache.clear()
        }
    }

    suspend fun setPresetMessage(
        preset: AwayModePreset,
        message: String,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        val key = AwayModeMetadataKeys.presetMessageKey(preset)
        val cleaned = message.trim().take(AwayModeSettings.MAX_REPLY_MESSAGE_LENGTH)
        try {
            if (cleaned.isEmpty() || cleaned == preset.defaultReplyText) {
                appMetadataDao.deleteByKey(key)
            } else {
                appMetadataDao.upsertValue(
                    key = key,
                    value = cleaned,
                    nowMillis = nowMillis,
                )
            }
        } finally {
            settingsCache.clear()
        }
    }

    suspend fun setAudienceScope(
        scope: AwayModeAudienceScope,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        try {
            appMetadataDao.upsertValue(
                key = AwayModeMetadataKeys.KEY_AUDIENCE_SCOPE,
                value = scope.storageKey,
                nowMillis = nowMillis,
            )
        } finally {
            settingsCache.clear()
        }
    }

    suspend fun setDoNotReplyExclusions(
        exclusions: List<String>,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        val sanitized = sanitizeExclusionList(exclusions)
        try {
            if (sanitized.isEmpty()) {
                appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS)
            } else {
                appMetadataDao.upsertValue(
                    key = AwayModeMetadataKeys.KEY_DO_NOT_REPLY_EXCLUSIONS,
                    value = sanitized.joinToString(separator = "\n"),
                    nowMillis = nowMillis,
                )
            }
        } finally {
            settingsCache.clear()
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
        try {
            appMetadataDao.upsertValue(
                key = AwayModeMetadataKeys.KEY_COOLDOWN_MINUTES,
                value = clamped.toString(),
                nowMillis = nowMillis,
            )
        } finally {
            settingsCache.clear()
        }
    }

    suspend fun setPauseWhileRoaming(
        enabled: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        try {
            appMetadataDao.upsertValue(
                key = AwayModeMetadataKeys.KEY_PAUSE_WHILE_ROAMING,
                value = enabled.toString(),
                nowMillis = nowMillis,
            )
        } finally {
            settingsCache.clear()
        }
    }

    suspend fun setCarrierCostAcknowledged(
        acknowledged: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        try {
            appMetadataDao.upsertValue(
                key = AwayModeMetadataKeys.KEY_CARRIER_COST_ACKNOWLEDGED,
                value = acknowledged.toString(),
                nowMillis = nowMillis,
            )
        } finally {
            settingsCache.clear()
        }
    }

    suspend fun setExpiresAtEpochMillis(
        expiresAtEpochMillis: Long?,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (!isUserUnlockedSafely()) return
        try {
            if (expiresAtEpochMillis == null || expiresAtEpochMillis <= 0L) {
                appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS)
            } else {
                appMetadataDao.upsertValue(
                    key = AwayModeMetadataKeys.KEY_EXPIRES_AT_EPOCH_MS,
                    value = expiresAtEpochMillis.toString(),
                    nowMillis = nowMillis,
                )
            }
        } finally {
            settingsCache.clear()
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
        try {
            if (updatedDisabled.isEmpty()) {
                appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS)
            } else {
                appMetadataDao.upsertValue(
                    key = AwayModeMetadataKeys.KEY_DISABLED_SUB_IDS,
                    value = updatedDisabled.sorted().joinToString(separator = ","),
                    nowMillis = nowMillis,
                )
            }
        } finally {
            settingsCache.clear()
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

    fun observeReplyLog(): Flow<List<AwayModeReplyLogEntry>> =
        appMetadataDao
            .observeByKeys(listOf(AwayModeMetadataKeys.KEY_REPLY_LOG))
            .map { rows ->
                if (!isUserUnlockedSafely()) {
                    emptyList()
                } else {
                    val raw = rows.firstOrNull { it.metadataKey == AwayModeMetadataKeys.KEY_REPLY_LOG }?.metadataValue
                    decodeReplyLog(raw)
                }
            }.catch { throwable ->
                if (throwable is CancellationException) throw throwable
                emit(emptyList())
            }.distinctUntilChanged()

    suspend fun loadReplyLog(): List<AwayModeReplyLogEntry> {
        if (!isUserUnlockedSafely()) return emptyList()
        val raw =
            runCatching {
                appMetadataDao.getByKey(AwayModeMetadataKeys.KEY_REPLY_LOG)?.metadataValue
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }.getOrNull()
        return decodeReplyLog(raw)
    }

    suspend fun appendReplyLogEntry(entry: AwayModeReplyLogEntry) {
        if (!isUserUnlockedSafely() || entry.normalizedSender.isBlank()) return
        val sanitized =
            entry.copy(
                normalizedSender = entry.normalizedSender.trim(),
                ruleLabel =
                    entry.ruleLabel
                        ?.trim()
                        ?.take(AwayModeSettings.MAX_SCHEDULE_RULE_LABEL_LENGTH)
                        ?.takeIf { it.isNotEmpty() },
            )
        replyLogMutex.withLock {
            val existing = loadReplyLog()
            val updated = (listOf(sanitized) + existing).take(AwayModeSettings.MAX_REPLY_LOG_ENTRIES)
            appMetadataDao.upsertValue(
                key = AwayModeMetadataKeys.KEY_REPLY_LOG,
                value = encodeReplyLog(updated),
                nowMillis = sanitized.sentAtEpochMillis,
            )
        }
    }

    suspend fun clearReplyLog() {
        if (!isUserUnlockedSafely()) return
        replyLogMutex.withLock {
            appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_REPLY_LOG)
        }
    }

    suspend fun restoreReplyLog(
        entries: List<AwayModeReplyLogEntry>,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<AwayModeReplyLogEntry> {
        if (!isUserUnlockedSafely()) return emptyList()
        val sanitized =
            entries
                .mapNotNull { entry ->
                    val sender = entry.normalizedSender.trim()
                    if (entry.sentAtEpochMillis <= 0L || sender.isEmpty()) {
                        null
                    } else {
                        entry.copy(
                            normalizedSender = sender,
                            ruleLabel =
                                entry.ruleLabel
                                    ?.trim()
                                    ?.take(AwayModeSettings.MAX_SCHEDULE_RULE_LABEL_LENGTH)
                                    ?.takeIf { it.isNotEmpty() },
                        )
                    }
                }.take(AwayModeSettings.MAX_REPLY_LOG_ENTRIES)
        return replyLogMutex.withLock {
            val existing = loadReplyLog()
            val merged = (existing + sanitized).distinct().take(AwayModeSettings.MAX_REPLY_LOG_ENTRIES)
            if (merged.isEmpty()) {
                appMetadataDao.deleteByKey(AwayModeMetadataKeys.KEY_REPLY_LOG)
            } else {
                appMetadataDao.upsertValue(
                    key = AwayModeMetadataKeys.KEY_REPLY_LOG,
                    value = encodeReplyLog(merged),
                    nowMillis = nowMillis,
                )
            }
            merged
        }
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
            val scheduleRules = decodeScheduleRules(valuesByKey[AwayModeMetadataKeys.KEY_SCHEDULE_RULES])
            val schedulePausedUntilEpochMillis =
                valuesByKey[AwayModeMetadataKeys.KEY_SCHEDULE_PAUSED_UNTIL_EPOCH_MS]
                    ?.trim()
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }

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
                scheduleRules = scheduleRules,
                schedulePausedUntilEpochMillis = schedulePausedUntilEpochMillis,
            )
        }

        internal fun sanitizeScheduleRule(rule: AwayModeScheduleRule): AwayModeScheduleRule? {
            val cleanedId = rule.id.trim()
            if (cleanedId.isEmpty() || rule.activeDays.isEmpty()) return null
            return rule.copy(
                id = cleanedId,
                label = rule.label.trim().take(AwayModeSettings.MAX_SCHEDULE_RULE_LABEL_LENGTH),
                startMinutesOfDay = AwayModeScheduleRule.normalizeMinutesOfDay(rule.startMinutesOfDay),
                endMinutesOfDay = AwayModeScheduleRule.normalizeMinutesOfDay(rule.endMinutesOfDay),
            )
        }

        internal fun sanitizeScheduleRules(rules: List<AwayModeScheduleRule>): List<AwayModeScheduleRule> {
            val seenIds = mutableSetOf<String>()
            val result = mutableListOf<AwayModeScheduleRule>()
            for (rule in rules) {
                val sanitized = sanitizeScheduleRule(rule) ?: continue
                if (seenIds.add(sanitized.id)) {
                    result += sanitized
                    if (result.size >= AwayModeSettings.MAX_SCHEDULE_RULES) break
                }
            }
            return result
        }

        internal fun encodeScheduleRules(rules: List<AwayModeScheduleRule>): String {
            val array = JSONArray()
            sanitizeScheduleRules(rules).forEach { rule ->
                array.put(
                    JSONObject().apply {
                        put(JSON_KEY_ID, rule.id)
                        put(JSON_KEY_LABEL, rule.label)
                        put(JSON_KEY_ENABLED, rule.enabled)
                        put(JSON_KEY_ACTIVE_DAYS, AwayModeScheduleRule.serializeDays(rule.activeDays))
                        put(JSON_KEY_START_MINUTES, rule.normalizedStartMinutes)
                        put(JSON_KEY_END_MINUTES, rule.normalizedEndMinutes)
                        put(JSON_KEY_PRESET, rule.preset.storageKey)
                    },
                )
            }
            return array.toString()
        }

        internal fun decodeScheduleRules(raw: String?): List<AwayModeScheduleRule> {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return emptyList()
            val array = runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
            val parsed = mutableListOf<AwayModeScheduleRule>()
            for (index in 0 until array.length()) {
                val obj = array.optJSONObject(index) ?: continue
                val id = obj.optString(JSON_KEY_ID).trim()
                val activeDays = AwayModeScheduleRule.parseDays(obj.optString(JSON_KEY_ACTIVE_DAYS))
                if (id.isEmpty() || activeDays.isEmpty()) continue
                val startMinutes =
                    obj.optInt(JSON_KEY_START_MINUTES, AwayModeScheduleRule.DEFAULT_START_MINUTES)
                val endMinutes =
                    obj.optInt(JSON_KEY_END_MINUTES, AwayModeScheduleRule.DEFAULT_END_MINUTES)
                parsed +=
                    AwayModeScheduleRule(
                        id = id,
                        label = obj.optString(JSON_KEY_LABEL).trim().take(AwayModeSettings.MAX_SCHEDULE_RULE_LABEL_LENGTH),
                        enabled = obj.optBoolean(JSON_KEY_ENABLED, true),
                        activeDays = activeDays,
                        startMinutesOfDay = AwayModeScheduleRule.normalizeMinutesOfDay(startMinutes),
                        endMinutesOfDay = AwayModeScheduleRule.normalizeMinutesOfDay(endMinutes),
                        preset = AwayModePreset.fromStorageKey(obj.optString(JSON_KEY_PRESET)),
                    )
            }
            return sanitizeScheduleRules(parsed)
        }

        internal fun encodeReplyLog(entries: List<AwayModeReplyLogEntry>): String {
            val array = JSONArray()
            entries.take(AwayModeSettings.MAX_REPLY_LOG_ENTRIES).forEach { entry ->
                array.put(
                    JSONObject().apply {
                        put(JSON_KEY_SENT_AT, entry.sentAtEpochMillis)
                        put(JSON_KEY_SENDER, entry.normalizedSender)
                        put(JSON_KEY_PRESET, entry.preset.storageKey)
                        if (!entry.ruleLabel.isNullOrBlank()) {
                            put(JSON_KEY_RULE_LABEL, entry.ruleLabel)
                        }
                        put(JSON_KEY_SUB_ID, entry.subscriptionId)
                        put(JSON_KEY_OUTCOME, entry.outcome.storageKey)
                    },
                )
            }
            return array.toString()
        }

        internal fun decodeReplyLog(raw: String?): List<AwayModeReplyLogEntry> {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return emptyList()
            val array = runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
            val parsed = mutableListOf<AwayModeReplyLogEntry>()
            for (index in 0 until array.length()) {
                val obj = array.optJSONObject(index) ?: continue
                val sentAt = obj.optLong(JSON_KEY_SENT_AT, -1L)
                val sender = obj.optString(JSON_KEY_SENDER).trim()
                if (sentAt <= 0L || sender.isEmpty()) continue
                val ruleLabel =
                    obj
                        .optString(JSON_KEY_RULE_LABEL)
                        .trim()
                        .take(AwayModeSettings.MAX_SCHEDULE_RULE_LABEL_LENGTH)
                        .takeIf { it.isNotEmpty() }
                parsed +=
                    AwayModeReplyLogEntry(
                        sentAtEpochMillis = sentAt,
                        normalizedSender = sender,
                        preset = AwayModePreset.fromStorageKey(obj.optString(JSON_KEY_PRESET)),
                        ruleLabel = ruleLabel,
                        subscriptionId = obj.optInt(JSON_KEY_SUB_ID, SubscriptionManager.INVALID_SUBSCRIPTION_ID),
                        outcome = AwayModeReplyDeliveryOutcome.fromStorageKey(obj.optString(JSON_KEY_OUTCOME)),
                    )
                if (parsed.size >= AwayModeSettings.MAX_REPLY_LOG_ENTRIES) break
            }
            return parsed
        }

        private const val JSON_KEY_ID = "id"
        private const val JSON_KEY_LABEL = "label"
        private const val JSON_KEY_ENABLED = "enabled"
        private const val JSON_KEY_ACTIVE_DAYS = "activeDays"
        private const val JSON_KEY_START_MINUTES = "startMinutesOfDay"
        private const val JSON_KEY_END_MINUTES = "endMinutesOfDay"
        private const val JSON_KEY_PRESET = "preset"
        private const val JSON_KEY_SENT_AT = "sentAtEpochMillis"
        private const val JSON_KEY_SENDER = "normalizedSender"
        private const val JSON_KEY_RULE_LABEL = "ruleLabel"
        private const val JSON_KEY_SUB_ID = "subscriptionId"
        private const val JSON_KEY_OUTCOME = "outcome"

        private const val MIN_EXCLUSION_PHONE_DIGITS = 7
        private const val MAX_EXCLUSION_PHONE_DIGITS = 15

        fun normalizeExclusionEntry(rawAddress: String): String? {
            val trimmed = rawAddress.trim()
            if (trimmed.isEmpty()) return null
            if ('@' in trimmed || trimmed.any { it.isLetter() }) return null
            val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
            if (normalized.isBlank()) return null
            val digits = if (normalized.startsWith('+')) normalized.substring(1) else normalized
            if (digits.length !in MIN_EXCLUSION_PHONE_DIGITS..MAX_EXCLUSION_PHONE_DIGITS || !digits.all { it in '0'..'9' }) {
                return null
            }
            return normalized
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

private class AwayModeSettingsCache(
    private val appMetadataDao: AppMetadataDao,
    private val isUserUnlocked: () -> Boolean,
    private val settingsParser: (Map<String, String>) -> AwayModeSettings,
    observerDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private data class CachedAwayModeSettings(
        val valuesByKey: Map<String, String>,
        val settings: AwayModeSettings,
    )

    private val stateLock = Any()
    private val loadMutex = Mutex()
    private val cachedSettings = AtomicReference<CachedAwayModeSettings?>(null)
    private val observerJob = AtomicReference<Job?>(null)
    private val observerScope =
        CoroutineScope(SupervisorJob() + observerDispatcher + CoroutineExceptionHandler { _, _ -> })
    private var cacheGeneration: Long = 0L

    suspend fun getOrLoad(): AwayModeSettings {
        cachedSettings.get()?.let { return it.settings }
        return loadMutex.withLock {
            if (!isUserUnlocked()) return@withLock AwayModeSettings()
            cachedSettings.get()?.let { return@withLock it.settings }
            val loadGeneration = synchronized(stateLock) { cacheGeneration }
            val rowsResult =
                runCatching {
                    appMetadataDao.getByKeys(AwayModeMetadataKeys.ALL_SETTING_KEYS)
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }
            val rows =
                rowsResult.getOrElse {
                    clear()
                    return@withLock AwayModeSettings()
                }
            val valuesByKey = rows.associateBy({ it.metadataKey }, { it.metadataValue })
            val parsed = settingsParser(valuesByKey)
            synchronized(stateLock) {
                if (cacheGeneration == loadGeneration && isUserUnlocked()) {
                    cachedSettings.set(CachedAwayModeSettings(valuesByKey = valuesByKey, settings = parsed))
                    ensureObserverLocked(observerGeneration = loadGeneration)
                }
            }
            parsed
        }
    }

    fun clear() {
        synchronized(stateLock) {
            cacheGeneration++
            cachedSettings.set(null)
            observerJob.getAndSet(null)?.cancel()
        }
    }

    private fun clearIfGeneration(expectedGeneration: Long) {
        synchronized(stateLock) {
            if (cacheGeneration == expectedGeneration) {
                cacheGeneration++
                cachedSettings.set(null)
                observerJob.getAndSet(null)?.cancel()
            }
        }
    }

    private fun ensureObserverLocked(observerGeneration: Long) {
        val existing = observerJob.get()
        if (existing != null && existing.isActive) return
        val job =
            observerScope.launch {
                val collectResult =
                    runCatching {
                        appMetadataDao.observeByKeys(AwayModeMetadataKeys.ALL_SETTING_KEYS).collect { rows ->
                            if (synchronized(stateLock) { cacheGeneration != observerGeneration }) {
                                return@collect
                            }
                            if (!isUserUnlocked()) {
                                clearIfGeneration(observerGeneration)
                                return@collect
                            }
                            val valuesByKey = rows.associateBy({ it.metadataKey }, { it.metadataValue })
                            val current = cachedSettings.get()
                            if (current != null && current.valuesByKey == valuesByKey) {
                                return@collect
                            }
                            val parsed = settingsParser(valuesByKey)
                            synchronized(stateLock) {
                                if (cacheGeneration == observerGeneration && isUserUnlocked()) {
                                    cachedSettings.set(
                                        CachedAwayModeSettings(
                                            valuesByKey = valuesByKey,
                                            settings = parsed,
                                        ),
                                    )
                                }
                            }
                        }
                    }.onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }
                if (collectResult.isFailure) {
                    clearIfGeneration(observerGeneration)
                }
            }
        observerJob.getAndSet(job)?.cancel()
    }
}
