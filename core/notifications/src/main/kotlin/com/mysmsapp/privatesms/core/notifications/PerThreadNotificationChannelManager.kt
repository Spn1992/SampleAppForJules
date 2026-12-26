package com.mysmsapp.privatesms.core.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.ConversationVibrationPattern
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result of evaluating timed snooze metadata (`chat_snooze:*`) for a conversation.
 */
enum class ChatSnoozeStatus {
    /** No timed snooze metadata exists for the conversation. */
    NONE,

    /** A timed snooze window is currently active (`snoozeUntil > nowMillis`). */
    ACTIVE,

    /** A timed snooze window had expired (`snoozeUntil <= nowMillis`) and was cleaned up. */
    EXPIRED_AND_CLEARED,
}

internal data class ChatSnoozeReconciliationSnapshot(
    val status: ChatSnoozeStatus,
    val metadataByKey: Map<String, AppMetadataEntity>,
    val preferences: List<ConversationNotificationPreferenceEntity>,
)

/**
 * Manages PII-free dynamic Android [NotificationChannel]s for conversations with custom
 * per-chat notification preferences (`HIGH_PRIORITY`, `SILENT`, custom sound, vibration, or DND
 * bypass).
 *
 * Channel IDs use a deterministic truncated SHA-256 digest (`thread_custom_<16 hex>`) and generic
 * localized display names so system notification settings never leak contact names or phone
 * numbers, even while Whole-App Lock is active.
 */
@Singleton
@Suppress("TooManyFunctions")
class PerThreadNotificationChannelManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        @Suppress("LongParameterList")
        fun ensureChannelForConversation(
            threadId: Long?,
            sender: String?,
            alertLevel: ConversationAlertLevel = ConversationAlertLevel.DEFAULT,
            soundUri: String? = null,
            vibrationEnabled: Boolean? = null,
            bypassDnd: Boolean = false,
            vibrationPattern: ConversationVibrationPattern = ConversationVibrationPattern.DEFAULT,
        ): String =
            Companion.ensureChannelForConversation(
                context = context,
                threadId = threadId,
                sender = sender,
                alertLevel = alertLevel,
                soundUri = soundUri,
                vibrationEnabled = vibrationEnabled,
                bypassDnd = bypassDnd,
                vibrationPattern = vibrationPattern,
            )

        fun buildChannelSettingsIntent(
            threadId: Long?,
            sender: String?,
            alertLevel: ConversationAlertLevel = ConversationAlertLevel.DEFAULT,
            preference: ConversationNotificationPreferenceEntity? = null,
            vibrationPattern: ConversationVibrationPattern = ConversationVibrationPattern.DEFAULT,
        ): Intent =
            Companion.buildChannelSettingsIntent(
                context = context,
                threadId = threadId,
                sender = sender,
                alertLevel = alertLevel,
                preference = preference,
                vibrationPattern = vibrationPattern,
            )

        fun deleteChannelById(channelId: String) {
            Companion.deleteChannelById(context = context, channelId = channelId)
        }

        fun deleteAllPerThreadChannels(): Int = Companion.deleteAllPerThreadChannels(context = context)

        @Suppress("TooManyFunctions")
        companion object {
            const val CHANNEL_PREFIX: String = "thread_custom_"
            const val CHAT_SNOOZE_METADATA_PREFIX: String = "chat_snooze:"
            const val CHAT_NOTIF_MODE_METADATA_PREFIX: String = "chat_notif_mode:"
            private const val HASH_HEX_LENGTH: Int = 16
            private const val VIBRATION_CHANNEL_TOKEN_PREFIX: String = "_vib_"
            private const val ALERT_CHANNEL_SUFFIX_SILENT: String = "_silent"
            private const val ALERT_CHANNEL_SUFFIX_MUTED: String = "_muted"
            private const val VIBRATION_SHORT_PULSE_MS: Long = 100L
            private const val VIBRATION_LONG_PULSE_MS: Long = 1000L

            fun isPerThreadChannelId(channelId: String?): Boolean = !channelId.isNullOrBlank() && channelId.startsWith(CHANNEL_PREFIX)

            fun isSilentOrMutedChannelId(channelId: String?): Boolean =
                !channelId.isNullOrBlank() &&
                    isPerThreadChannelId(channelId) &&
                    (channelId.endsWith(ALERT_CHANNEL_SUFFIX_SILENT) || channelId.endsWith(ALERT_CHANNEL_SUFFIX_MUTED))

            fun vibrationTimingsForPattern(pattern: ConversationVibrationPattern): LongArray? =
                when (pattern) {
                    ConversationVibrationPattern.SHORT ->
                        longArrayOf(0L, VIBRATION_SHORT_PULSE_MS, VIBRATION_SHORT_PULSE_MS, VIBRATION_SHORT_PULSE_MS)
                    ConversationVibrationPattern.LONG -> longArrayOf(0L, VIBRATION_LONG_PULSE_MS)
                    ConversationVibrationPattern.DEFAULT,
                    ConversationVibrationPattern.OFF,
                    -> null
                }

            private fun vibrationChannelSuffix(pattern: ConversationVibrationPattern): String =
                when (pattern) {
                    ConversationVibrationPattern.DEFAULT -> ""
                    ConversationVibrationPattern.SHORT -> "${VIBRATION_CHANNEL_TOKEN_PREFIX}short"
                    ConversationVibrationPattern.LONG -> "${VIBRATION_CHANNEL_TOKEN_PREFIX}long"
                    ConversationVibrationPattern.OFF -> "${VIBRATION_CHANNEL_TOKEN_PREFIX}off"
                }

            private fun alertLevelChannelSuffix(alertLevel: ConversationAlertLevel): String =
                when (alertLevel) {
                    ConversationAlertLevel.SILENT -> ALERT_CHANNEL_SUFFIX_SILENT
                    ConversationAlertLevel.MUTED -> ALERT_CHANNEL_SUFFIX_MUTED
                    ConversationAlertLevel.DEFAULT,
                    ConversationAlertLevel.HIGH_PRIORITY,
                    -> ""
                }

            fun channelIdForThreadKey(
                threadKey: String,
                vibrationPattern: ConversationVibrationPattern = ConversationVibrationPattern.DEFAULT,
                alertLevel: ConversationAlertLevel = ConversationAlertLevel.DEFAULT,
            ): String {
                val normalized = threadKey.trim().lowercase(Locale.ROOT)
                val digest =
                    MessageDigest
                        .getInstance("SHA-256")
                        .digest(normalized.toByteArray(Charsets.UTF_8))
                val hex =
                    buildString(HASH_HEX_LENGTH) {
                        for (i in 0 until HASH_HEX_LENGTH / 2) {
                            append(String.format(Locale.ROOT, "%02x", digest[i].toInt() and 0xFF))
                        }
                    }
                val alertSuffix = alertLevelChannelSuffix(alertLevel)
                val effectiveSuffix =
                    if (alertSuffix.isNotEmpty()) {
                        alertSuffix
                    } else {
                        vibrationChannelSuffix(vibrationPattern)
                    }
                return "$CHANNEL_PREFIX$hex$effectiveSuffix"
            }

            /**
             * Returns the canonical thread key for a conversation (`"thread:<id>"` when [threadId]
             * is positive, otherwise `"sender:<normalized>"` or `"sender:<lower>"`).
             */
            fun canonicalThreadKey(
                threadId: Long?,
                sender: String?,
            ): String? {
                if (threadId != null && threadId > 0L) {
                    return "thread:$threadId"
                }
                val trimmedSender = sender.orEmpty().trim()
                if (trimmedSender.isEmpty()) return null
                val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
                return if (normalized.isNotEmpty()) {
                    "sender:$normalized"
                } else {
                    "sender:${trimmedSender.lowercase(Locale.ROOT)}"
                }
            }

            /**
             * Returns candidate preference keys in lookup priority order:
             * `thread:<id>` takes precedence over `sender:<lower>` and `sender:<normalized>`.
             */
            fun candidateThreadKeys(
                threadId: Long?,
                sender: String?,
            ): List<String> {
                val keys = LinkedHashSet<String>(3)
                if (threadId != null && threadId > 0L) {
                    keys.add("thread:$threadId")
                }
                val trimmedSender = sender.orEmpty().trim()
                if (trimmedSender.isNotEmpty()) {
                    val lower = trimmedSender.lowercase(Locale.ROOT)
                    keys.add("sender:$lower")
                    val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
                    if (normalized.isNotEmpty()) {
                        keys.add("sender:$normalized")
                    }
                }
                return keys.toList()
            }

            /**
             * Returns candidate `app_metadata` keys for timed chat snooze (`chat_snooze:*`),
             * covering both `feature/inbox` (`thread_<id>`, `<normalized>`) and canonical
             * (`thread:<id>`, `sender:<normalized>`, `sender:<lower>`) key formats.
             */
            fun candidateSnoozeMetadataKeys(
                threadId: Long?,
                sender: String?,
            ): List<String> {
                val keys = LinkedHashSet<String>(6)
                if (threadId != null && threadId > 0L) {
                    keys.add("${CHAT_SNOOZE_METADATA_PREFIX}thread_$threadId")
                    keys.add("${CHAT_SNOOZE_METADATA_PREFIX}thread:$threadId")
                }
                val trimmedSender = sender.orEmpty().trim()
                if (trimmedSender.isNotEmpty()) {
                    val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
                    val lower = trimmedSender.lowercase(Locale.ROOT)
                    if (normalized.isNotEmpty()) {
                        keys.add("$CHAT_SNOOZE_METADATA_PREFIX$normalized")
                        keys.add("${CHAT_SNOOZE_METADATA_PREFIX}sender:$normalized")
                    }
                    keys.add("$CHAT_SNOOZE_METADATA_PREFIX$lower")
                    keys.add("${CHAT_SNOOZE_METADATA_PREFIX}sender:$lower")
                }
                return keys.toList()
            }

            /**
             * Returns candidate `(metadataKey, canonicalThreadKey)` pairs for `chat_notif_mode:*`
             * lookup in priority order.
             */
            fun candidateNotificationModeMetadataKeys(
                threadId: Long?,
                sender: String?,
            ): List<Pair<String, String>> {
                val pairs = LinkedHashMap<String, String>(4)
                for (threadKey in candidateThreadKeys(threadId = threadId, sender = sender)) {
                    pairs["$CHAT_NOTIF_MODE_METADATA_PREFIX$threadKey"] = threadKey
                }
                if (threadId != null && threadId > 0L) {
                    pairs["${CHAT_NOTIF_MODE_METADATA_PREFIX}thread_$threadId"] = "thread:$threadId"
                }
                return pairs.entries.map { it.key to it.value }
            }

            /**
             * Parses persisted per-chat alert level strings from either
             * `ConversationNotificationPreferenceEntity` (`HIGH_PRIORITY`, `SILENT`, `MUTED`,
             * `DEFAULT`) or `chat_notif_mode:` metadata (`PRIORITY`, `SILENT`, `DEFAULT`).
             */
            fun parseAlertLevel(raw: String?): ConversationAlertLevel =
                when (raw?.trim()?.uppercase(Locale.ROOT)) {
                    "PRIORITY",
                    ConversationAlertLevel.HIGH_PRIORITY.name,
                    -> ConversationAlertLevel.HIGH_PRIORITY
                    ConversationAlertLevel.SILENT.name -> ConversationAlertLevel.SILENT
                    ConversationAlertLevel.MUTED.name -> ConversationAlertLevel.MUTED
                    else -> ConversationAlertLevel.DEFAULT
                }

            fun resolveEffectiveAlertLevel(preference: ConversationNotificationPreferenceEntity): ConversationAlertLevel =
                if (preference.isMuted) {
                    ConversationAlertLevel.MUTED
                } else {
                    parseAlertLevel(preference.alertLevel)
                }

            fun resolveEffectiveAlertLevel(
                preference: ConversationNotificationPreferenceEntity,
                nowMillis: Long,
            ): ConversationAlertLevel {
                if (preference.isEffectivelyMutedAt(nowMillis)) {
                    return ConversationAlertLevel.MUTED
                }
                val parsed = parseAlertLevel(preference.alertLevel)
                return if (parsed == ConversationAlertLevel.MUTED) {
                    ConversationAlertLevel.DEFAULT
                } else {
                    parsed
                }
            }

            fun hasEffectiveCustomChannelOverrides(preference: ConversationNotificationPreferenceEntity): Boolean {
                val alertLevel = resolveEffectiveAlertLevel(preference)
                return alertLevel != ConversationAlertLevel.MUTED &&
                    (
                        alertLevel != ConversationAlertLevel.DEFAULT ||
                            !preference.soundUri.isNullOrBlank() ||
                            preference.vibrationEnabled != null ||
                            preference.resolvedVibrationPattern() != ConversationVibrationPattern.DEFAULT ||
                            preference.bypassDnd
                    )
            }

            /**
             * Resolves the highest-priority [ConversationNotificationPreferenceEntity] for a
             * conversation in a single batched database query.
             */
            suspend fun resolvePreferenceForConversation(
                dao: ConversationNotificationPreferenceDao,
                threadId: Long?,
                sender: String?,
            ): ConversationNotificationPreferenceEntity? {
                val keys = candidateThreadKeys(threadId = threadId, sender = sender)
                if (keys.isEmpty()) return null
                val matchesByKey = dao.getByThreadKeys(keys).associateBy { it.threadKey }
                return keys.firstNotNullOfOrNull { key -> matchesByKey[key] }
            }

            /**
             * Resolves the effective per-chat notification preference by combining
             * [ConversationNotificationPreferenceDao] with `chat_notif_mode:` entries in
             * [AppMetadataDao] (supporting `PRIORITY` / `HIGH_PRIORITY` / `SILENT` / `DEFAULT`).
             */
            suspend fun resolveEffectivePreferenceForConversation(
                preferenceDao: ConversationNotificationPreferenceDao?,
                appMetadataDao: AppMetadataDao?,
                threadId: Long?,
                sender: String?,
            ): ConversationNotificationPreferenceEntity? {
                val dbPref =
                    preferenceDao?.let { dao ->
                        runCatching {
                            resolvePreferenceForConversation(dao = dao, threadId = threadId, sender = sender)
                        }.onFailure { throwable ->
                            if (throwable is CancellationException) throw throwable
                        }.getOrNull()
                    }
                val metadataMatch =
                    appMetadataDao?.let { dao ->
                        val candidates = candidateNotificationModeMetadataKeys(threadId = threadId, sender = sender)
                        if (candidates.isEmpty()) {
                            null
                        } else {
                            runCatching {
                                val metadataKeys = candidates.map { it.first }
                                val entitiesByKey = dao.getByKeys(metadataKeys).associateBy { it.metadataKey }
                                candidates.firstNotNullOfOrNull { (metadataKey, canonicalKey) ->
                                    entitiesByKey[metadataKey]?.let { entity -> canonicalKey to entity }
                                }
                            }.onFailure { throwable ->
                                if (throwable is CancellationException) throw throwable
                            }.getOrNull()
                        }
                    } ?: return dbPref
                return mergePreferenceWithMetadata(
                    dbPref = dbPref,
                    metadataThreadKey = metadataMatch.first,
                    metadataValue = metadataMatch.second.metadataValue,
                    metadataUpdatedAt = metadataMatch.second.updatedAtEpochMillis,
                )
            }

            private fun mergePreferenceWithMetadata(
                dbPref: ConversationNotificationPreferenceEntity?,
                metadataThreadKey: String,
                metadataValue: String,
                metadataUpdatedAt: Long,
            ): ConversationNotificationPreferenceEntity? {
                val metadataAlertLevel = parseAlertLevel(metadataValue)
                if (dbPref == null) {
                    if (metadataAlertLevel == ConversationAlertLevel.DEFAULT) return null
                    return ConversationNotificationPreferenceEntity(
                        threadKey = metadataThreadKey,
                        alertLevel = metadataAlertLevel.name,
                        isMuted = metadataAlertLevel == ConversationAlertLevel.MUTED,
                        updatedAtEpochMillis = metadataUpdatedAt,
                    )
                }
                val dbAlertLevel = resolveEffectiveAlertLevel(dbPref)
                if (dbAlertLevel == ConversationAlertLevel.MUTED) return dbPref
                val shouldApplyMetadataLevel =
                    if (dbAlertLevel == ConversationAlertLevel.DEFAULT) {
                        metadataAlertLevel != ConversationAlertLevel.DEFAULT &&
                            (dbPref.updatedAtEpochMillis == 0L || metadataUpdatedAt >= dbPref.updatedAtEpochMillis)
                    } else {
                        metadataUpdatedAt > dbPref.updatedAtEpochMillis
                    }
                return if (shouldApplyMetadataLevel) {
                    dbPref.copy(
                        alertLevel = metadataAlertLevel.name,
                        isMuted = metadataAlertLevel == ConversationAlertLevel.MUTED,
                        updatedAtEpochMillis = metadataUpdatedAt,
                    )
                } else {
                    dbPref
                }
            }

            /**
             * Evaluates timed snooze metadata (`chat_snooze:*`) for a conversation against
             * [nowMillis].
             *
             * - If any matching snooze window is still active (`snoozeUntil > nowMillis`), returns
             *   [ChatSnoozeStatus.ACTIVE].
             * - If all matching snooze windows have expired (`snoozeUntil <= nowMillis`), deletes
             *   the expired snooze metadata keys and clears any snooze-leaked `isMuted` state in
             *   [threadTriageStateDao] and [conversationNotificationPreferenceDao], returning
             *   [ChatSnoozeStatus.EXPIRED_AND_CLEARED].
             * - Otherwise returns [ChatSnoozeStatus.NONE].
             */
            @Suppress("LongParameterList")
            suspend fun reconcileChatSnoozeState(
                appMetadataDao: AppMetadataDao?,
                threadTriageStateDao: ThreadTriageStateDao?,
                conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao?,
                threadId: Long?,
                sender: String?,
                nowMillis: Long = System.currentTimeMillis(),
            ): ChatSnoozeStatus =
                reconcileChatSnoozeStateWithSnapshot(
                    appMetadataDao = appMetadataDao,
                    threadTriageStateDao = threadTriageStateDao,
                    conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
                    threadId = threadId,
                    sender = sender,
                    nowMillis = nowMillis,
                ).status

            @Suppress("LongParameterList")
            internal suspend fun reconcileChatSnoozeStateWithSnapshot(
                appMetadataDao: AppMetadataDao?,
                threadTriageStateDao: ThreadTriageStateDao?,
                conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao?,
                threadId: Long?,
                sender: String?,
                nowMillis: Long = System.currentTimeMillis(),
                additionalMetadataKeys: List<String> = emptyList(),
            ): ChatSnoozeReconciliationSnapshot =
                executeChatSnoozeReconciliation(
                    appMetadataDao = appMetadataDao,
                    threadTriageStateDao = threadTriageStateDao,
                    conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
                    threadId = threadId,
                    sender = sender,
                    nowMillis = nowMillis,
                    additionalMetadataKeys = additionalMetadataKeys,
                    clearLeakedMuteState = { preloadedPrefs ->
                        clearLeakedSnoozeMuteState(
                            threadTriageStateDao = threadTriageStateDao,
                            conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
                            threadId = threadId,
                            sender = sender,
                            nowMillis = nowMillis,
                            preloadedPrefs = preloadedPrefs,
                        )
                    },
                )

            @Suppress("LongParameterList")
            private suspend fun clearLeakedSnoozeMuteState(
                threadTriageStateDao: ThreadTriageStateDao?,
                conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao?,
                threadId: Long?,
                sender: String?,
                nowMillis: Long,
                preloadedPrefs: List<ConversationNotificationPreferenceEntity>,
            ): List<ConversationNotificationPreferenceEntity> {
                val candidateKeys = candidateThreadKeys(threadId = threadId, sender = sender)
                if (threadTriageStateDao != null) {
                    clearLeakedTriageMuteState(
                        threadTriageStateDao = threadTriageStateDao,
                        candidateKeys = candidateKeys,
                        sender = sender,
                        nowMillis = nowMillis,
                    )
                }
                return if (conversationNotificationPreferenceDao != null && preloadedPrefs.isNotEmpty()) {
                    clearLeakedPreferenceMuteState(
                        conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
                        prefs = preloadedPrefs,
                        nowMillis = nowMillis,
                    )
                } else {
                    preloadedPrefs
                }
            }

            private suspend fun clearLeakedTriageMuteState(
                threadTriageStateDao: ThreadTriageStateDao,
                candidateKeys: List<String>,
                sender: String?,
                nowMillis: Long,
            ) {
                val clearedKeys = HashSet<String>()
                for (key in candidateKeys) {
                    val existing =
                        runCatching { threadTriageStateDao.getByThreadKey(key) }
                            .onFailure { throwable ->
                                if (throwable is CancellationException) throw throwable
                            }.getOrNull()
                    if (existing != null && existing.isMuted) {
                        runCatching {
                            threadTriageStateDao.upsert(existing.copy(isMuted = false, updatedAtMillis = nowMillis))
                        }.onFailure { throwable ->
                            if (throwable is CancellationException) throw throwable
                        }
                        clearedKeys.add(existing.threadKey)
                    }
                }
                val trimmedSender = sender.orEmpty().trim()
                if (trimmedSender.isEmpty()) return
                val lowerSender = trimmedSender.lowercase(Locale.ROOT)
                val normalizedSender = SenderAddressNormalizer.DEFAULT.normalize(trimmedSender)
                val mutedRows =
                    runCatching { threadTriageStateDao.getMutedStates() }
                        .onFailure { throwable ->
                            if (throwable is CancellationException) throw throwable
                        }.getOrDefault(emptyList())
                for (row in mutedRows) {
                    if (row.threadKey in clearedKeys) continue
                    if (matchesMutedSenderKey(row.threadKey, lowerSender, normalizedSender)) {
                        runCatching {
                            threadTriageStateDao.upsert(row.copy(isMuted = false, updatedAtMillis = nowMillis))
                        }.onFailure { throwable ->
                            if (throwable is CancellationException) throw throwable
                        }
                    }
                }
            }

            private suspend fun clearLeakedPreferenceMuteState(
                conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
                prefs: List<ConversationNotificationPreferenceEntity>,
                nowMillis: Long,
            ): List<ConversationNotificationPreferenceEntity> {
                val updatedPrefs = ArrayList<ConversationNotificationPreferenceEntity>(prefs.size)
                for (pref in prefs) {
                    val hasExpiredTimedMute = pref.isTimedMuteExpired(nowMillis)
                    if (!hasExpiredTimedMute && resolveEffectiveAlertLevel(pref) != ConversationAlertLevel.MUTED && !pref.isMuted) {
                        updatedPrefs += pref
                        continue
                    }
                    val updatedAlertLevel =
                        if (parseAlertLevel(pref.alertLevel) == ConversationAlertLevel.MUTED) {
                            ConversationAlertLevel.DEFAULT.name
                        } else {
                            pref.alertLevel
                        }
                    val clearedPref =
                        pref.copy(
                            isMuted = false,
                            alertLevel = updatedAlertLevel,
                            mutedUntilEpochMillis = null,
                            updatedAtEpochMillis = nowMillis,
                        )
                    val succeeded =
                        runCatching {
                            conversationNotificationPreferenceDao.upsert(clearedPref)
                        }.onFailure { throwable ->
                            if (throwable is CancellationException) throw throwable
                        }.isSuccess
                    updatedPrefs += if (succeeded) clearedPref else pref
                }
                return updatedPrefs
            }

            /**
             * Ensures an isolated, PII-free per-thread [NotificationChannel] (`thread_custom_<16 hex>`)
             * exists for the given conversation and returns its channel ID.
             *
             * Falls back to [NotificationChannelRouter.CHANNEL_PERSONAL] only when neither a valid
             * [threadId] nor a non-blank [sender] is provided.
             */
            @Suppress("LongParameterList")
            fun ensureChannelForConversation(
                context: Context,
                threadId: Long?,
                sender: String?,
                alertLevel: ConversationAlertLevel = ConversationAlertLevel.DEFAULT,
                soundUri: String? = null,
                vibrationEnabled: Boolean? = null,
                bypassDnd: Boolean = false,
                vibrationPattern: ConversationVibrationPattern = ConversationVibrationPattern.DEFAULT,
            ): String {
                val threadKey =
                    canonicalThreadKey(threadId = threadId, sender = sender)
                        ?: return NotificationChannelRouter.CHANNEL_PERSONAL
                val storedPattern = vibrationPattern.takeIf { it != ConversationVibrationPattern.DEFAULT }?.name
                val preference =
                    ConversationNotificationPreferenceEntity(
                        threadKey = threadKey,
                        alertLevel = alertLevel.name,
                        isMuted = alertLevel == ConversationAlertLevel.MUTED,
                        soundUri = soundUri,
                        vibrationEnabled = vibrationEnabled,
                        bypassDnd = bypassDnd,
                        customChannelId = channelIdForThreadKey(threadKey, vibrationPattern, alertLevel),
                        vibrationPattern = storedPattern,
                    )
                return ensurePerThreadChannel(context = context, preference = preference)
            }

            /**
             * Returns the existing isolated per-thread channel ID (`thread_custom_<16 hex>` or
             * pattern-rotated variant) if one is already registered in [NotificationManager] for
             * this conversation, or `null` otherwise.
             *
             * By default (`includeSilentOrMuted = false`), silent/muted channels and channels with
             * `importance <= IMPORTANCE_LOW` are ignored so audible/default chats never fall back
             * to a silenced channel.
             */
            fun findExistingPerThreadChannelId(
                context: Context,
                threadId: Long?,
                sender: String?,
                includeSilentOrMuted: Boolean = false,
            ): String? {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return null
                val keys = candidateThreadKeys(threadId = threadId, sender = sender)
                for (key in keys) {
                    val found = PerThreadChannelRotationSupport.findExistingChannelIdForThreadKey(manager, key, includeSilentOrMuted)
                    if (found != null) {
                        return found
                    }
                }
                return null
            }

            internal fun isAudibleChannel(channel: NotificationChannel): Boolean =
                !isSilentOrMutedChannelId(channel.id) && channel.importance > NotificationManager.IMPORTANCE_LOW

            /**
             * Ensures an isolated, PII-free `thread_custom_<16 hex>` channel exists for the
             * conversation and builds a [Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS] intent
             * targeting that isolated channel so editing one chat's sound/vibration never alters
             * other conversations on the shared `messages_personal` channel.
             */
            @Suppress("LongParameterList")
            fun buildChannelSettingsIntent(
                context: Context,
                threadId: Long?,
                sender: String?,
                alertLevel: ConversationAlertLevel = ConversationAlertLevel.DEFAULT,
                preference: ConversationNotificationPreferenceEntity? = null,
                vibrationPattern: ConversationVibrationPattern = ConversationVibrationPattern.DEFAULT,
            ): Intent {
                val channelId =
                    if (preference != null) {
                        ensurePerThreadChannel(context = context, preference = preference)
                    } else {
                        ensureChannelForConversation(
                            context = context,
                            threadId = threadId,
                            sender = sender,
                            alertLevel = alertLevel,
                            vibrationPattern = vibrationPattern,
                        )
                    }
                return Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }

            fun ensurePerThreadChannel(
                context: Context,
                preference: ConversationNotificationPreferenceEntity,
            ): String {
                val alertLevel = resolveEffectiveAlertLevel(preference)
                val vibrationPattern = preference.resolvedVibrationPattern()
                val manager = context.getSystemService(NotificationManager::class.java)
                val previousChannelId = PerThreadChannelRotationSupport.resolvePreviousChannelIdForRotation(manager, preference)
                val channelId =
                    PerThreadChannelRotationSupport.resolveTargetPerThreadChannelId(
                        preference = preference,
                        alertLevel = alertLevel,
                        vibrationPattern = vibrationPattern,
                        previousChannelId = previousChannelId,
                    )
                if (manager == null) return channelId

                val previousChannel =
                    previousChannelId
                        ?.takeIf { it != channelId }
                        ?.let { id -> runCatching { manager.getNotificationChannel(id) }.getOrNull() }
                val channel =
                    PerThreadChannelRotationSupport.buildPerThreadNotificationChannel(
                        context = context,
                        channelId = channelId,
                        alertLevel = alertLevel,
                        preference = preference,
                        previousChannel = previousChannel,
                    )
                manager.createNotificationChannel(channel)
                if (previousChannelId != null && previousChannelId != channelId) {
                    deleteChannelById(context = context, channelId = previousChannelId)
                }
                return channelId
            }

            fun deleteChannelById(
                context: Context,
                channelId: String,
            ) {
                if (!isPerThreadChannelId(channelId)) return
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                runCatching { manager.deleteNotificationChannel(channelId) }
            }

            /**
             * Deletes [channelId] if it is a per-thread channel and does NOT carry user-configured
             * audible system customizations (such as a custom system ringtone or DND bypass).
             * Silent, muted, and low/none-importance channels are always deleted.
             */
            fun deleteChannelIfUncustomized(
                context: Context,
                channelId: String,
            ): Boolean {
                if (!isPerThreadChannelId(channelId)) return false
                val manager = context.getSystemService(NotificationManager::class.java) ?: return false
                val existing = runCatching { manager.getNotificationChannel(channelId) }.getOrNull() ?: return false
                if (PerThreadChannelRotationSupport.hasUserSystemChannelCustomization(existing)) return false
                return runCatching { manager.deleteNotificationChannel(channelId) }.isSuccess
            }

            fun deleteAllPerThreadChannels(context: Context): Int {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return 0
                val channelsToDelete =
                    runCatching {
                        manager.notificationChannels
                            .orEmpty()
                            .map { it.id }
                            .filter { isPerThreadChannelId(it) }
                    }.getOrDefault(emptyList())
                var deleted = 0
                for (channelId in channelsToDelete) {
                    if (runCatching { manager.deleteNotificationChannel(channelId) }.isSuccess) {
                        deleted += 1
                    }
                }
                return deleted
            }
        }
    }

@Suppress("LongParameterList", "ReturnCount")
private suspend fun executeChatSnoozeReconciliation(
    appMetadataDao: AppMetadataDao?,
    threadTriageStateDao: ThreadTriageStateDao?,
    conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao?,
    threadId: Long?,
    sender: String?,
    nowMillis: Long,
    additionalMetadataKeys: List<String>,
    clearLeakedMuteState: suspend (
        List<ConversationNotificationPreferenceEntity>,
    ) -> List<ConversationNotificationPreferenceEntity>,
): ChatSnoozeReconciliationSnapshot {
    val snoozeKeys = PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(threadId, sender)
    val candidateKeys = PerThreadNotificationChannelManager.candidateThreadKeys(threadId, sender)
    val combinedKeys = if (additionalMetadataKeys.isEmpty()) snoozeKeys else (snoozeKeys + additionalMetadataKeys).distinct()
    if (combinedKeys.isEmpty() && candidateKeys.isEmpty()) {
        return ChatSnoozeReconciliationSnapshot(
            status = ChatSnoozeStatus.NONE,
            metadataByKey = emptyMap(),
            preferences = emptyList(),
        )
    }

    val metadataByKey = loadSnoozeMetadataByKey(appMetadataDao, combinedKeys)
    val (hasActiveSnooze, expiredKeys) = inspectSnoozeMetadata(snoozeKeys, metadataByKey, nowMillis)
    if (hasActiveSnooze) {
        return ChatSnoozeReconciliationSnapshot(
            status = ChatSnoozeStatus.ACTIVE,
            metadataByKey = metadataByKey,
            preferences = emptyList(),
        )
    }

    val loadedPrefs = loadNotificationPreferences(conversationNotificationPreferenceDao, candidateKeys)
    val (hasActiveTimedPref, hasExpiredTimedPref) = inspectTimedPreferenceState(loadedPrefs, nowMillis)
    if (hasActiveTimedPref) {
        return ChatSnoozeReconciliationSnapshot(
            status = ChatSnoozeStatus.ACTIVE,
            metadataByKey = metadataByKey,
            preferences = loadedPrefs,
        )
    }
    if (expiredKeys.isEmpty() && !hasExpiredTimedPref) {
        return ChatSnoozeReconciliationSnapshot(
            status = ChatSnoozeStatus.NONE,
            metadataByKey = metadataByKey,
            preferences = loadedPrefs,
        )
    }

    deleteExpiredSnoozeKeys(appMetadataDao, expiredKeys)
    val updatedPrefs =
        if (threadTriageStateDao != null || conversationNotificationPreferenceDao != null) {
            clearLeakedMuteState(loadedPrefs)
        } else {
            loadedPrefs
        }
    return ChatSnoozeReconciliationSnapshot(
        status = ChatSnoozeStatus.EXPIRED_AND_CLEARED,
        metadataByKey = metadataByKey,
        preferences = updatedPrefs,
    )
}

private suspend fun loadSnoozeMetadataByKey(
    appMetadataDao: AppMetadataDao?,
    keys: List<String>,
): Map<String, AppMetadataEntity> {
    if (appMetadataDao == null || keys.isEmpty()) return emptyMap()
    return runCatching {
        appMetadataDao.getByKeys(keys).associateBy { it.metadataKey }
    }.onFailure { throwable ->
        if (throwable is CancellationException) throw throwable
    }.getOrDefault(emptyMap())
}

private fun inspectSnoozeMetadata(
    snoozeKeys: List<String>,
    metadataByKey: Map<String, AppMetadataEntity>,
    nowMillis: Long,
): Pair<Boolean, List<String>> {
    if (snoozeKeys.isEmpty() || metadataByKey.isEmpty()) return false to emptyList()
    var hasActive = false
    val expiredKeys = mutableListOf<String>()
    for (key in snoozeKeys) {
        val storedUntil = metadataByKey[key]?.metadataValue?.trim()?.toLongOrNull() ?: continue
        if (storedUntil > nowMillis) hasActive = true else expiredKeys.add(key)
    }
    return hasActive to expiredKeys
}

private suspend fun loadNotificationPreferences(
    dao: ConversationNotificationPreferenceDao?,
    candidateKeys: List<String>,
): List<ConversationNotificationPreferenceEntity> {
    if (dao == null || candidateKeys.isEmpty()) return emptyList()
    return runCatching { dao.getByThreadKeys(candidateKeys) }
        .onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(emptyList())
}

private fun inspectTimedPreferenceState(
    prefs: List<ConversationNotificationPreferenceEntity>,
    nowMillis: Long,
): Pair<Boolean, Boolean> {
    if (prefs.isEmpty()) return false to false
    var hasActive = false
    var hasExpired = false
    for (pref in prefs) {
        val until = pref.mutedUntilEpochMillis ?: continue
        if (until > nowMillis) hasActive = true else hasExpired = true
    }
    return hasActive to hasExpired
}

private suspend fun deleteExpiredSnoozeKeys(
    appMetadataDao: AppMetadataDao?,
    expiredKeys: List<String>,
) {
    for (expiredKey in expiredKeys) {
        runCatching { appMetadataDao?.deleteByKey(expiredKey) }
            .onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
            }
    }
}

private object PerThreadChannelRotationSupport {
    fun findExistingChannelIdForThreadKey(
        manager: NotificationManager,
        threadKey: String,
        includeSilentOrMuted: Boolean,
    ): String? {
        for (pattern in ConversationVibrationPattern.entries) {
            val candidateId =
                PerThreadNotificationChannelManager.channelIdForThreadKey(
                    threadKey = threadKey,
                    vibrationPattern = pattern,
                    alertLevel = ConversationAlertLevel.DEFAULT,
                )
            val existing = runCatching { manager.getNotificationChannel(candidateId) }.getOrNull()
            if (existing != null && (includeSilentOrMuted || PerThreadNotificationChannelManager.isAudibleChannel(existing))) {
                return candidateId
            }
        }
        if (includeSilentOrMuted) {
            for (level in listOf(ConversationAlertLevel.SILENT, ConversationAlertLevel.MUTED)) {
                val candidateId =
                    PerThreadNotificationChannelManager.channelIdForThreadKey(
                        threadKey = threadKey,
                        alertLevel = level,
                    )
                if (runCatching { manager.getNotificationChannel(candidateId) }.getOrNull() != null) {
                    return candidateId
                }
            }
        }
        return null
    }

    fun hasUserSystemChannelCustomization(channel: NotificationChannel): Boolean {
        if (!PerThreadNotificationChannelManager.isAudibleChannel(channel)) return false
        val hasCustomSound =
            channel.sound != null && channel.sound != Settings.System.DEFAULT_NOTIFICATION_URI
        return hasCustomSound || channel.canBypassDnd()
    }

    fun resolvePreviousChannelIdForRotation(
        manager: NotificationManager?,
        preference: ConversationNotificationPreferenceEntity,
    ): String? {
        val explicitPreviousId =
            preference.customChannelId?.takeIf { PerThreadNotificationChannelManager.isPerThreadChannelId(it) }
        return explicitPreviousId
            ?: manager?.let { findExistingChannelIdForThreadKey(it, preference.threadKey, includeSilentOrMuted = false) }
    }

    fun resolveTargetPerThreadChannelId(
        preference: ConversationNotificationPreferenceEntity,
        alertLevel: ConversationAlertLevel,
        vibrationPattern: ConversationVibrationPattern,
        previousChannelId: String?,
    ): String {
        val isAudible = alertLevel != ConversationAlertLevel.SILENT && alertLevel != ConversationAlertLevel.MUTED
        val canReusePrevious =
            previousChannelId != null &&
                !previousChannelId.contains("_vib_") &&
                !PerThreadNotificationChannelManager.isSilentOrMutedChannelId(previousChannelId)
        return if (isAudible && vibrationPattern == ConversationVibrationPattern.DEFAULT && canReusePrevious) {
            previousChannelId
        } else {
            PerThreadNotificationChannelManager.channelIdForThreadKey(
                threadKey = preference.threadKey,
                vibrationPattern = vibrationPattern,
                alertLevel = alertLevel,
            )
        }
    }

    fun buildPerThreadNotificationChannel(
        context: Context,
        channelId: String,
        alertLevel: ConversationAlertLevel,
        preference: ConversationNotificationPreferenceEntity,
        previousChannel: NotificationChannel?,
    ): NotificationChannel {
        val importance =
            when (alertLevel) {
                ConversationAlertLevel.MUTED -> NotificationManager.IMPORTANCE_NONE
                ConversationAlertLevel.SILENT -> NotificationManager.IMPORTANCE_LOW
                ConversationAlertLevel.HIGH_PRIORITY,
                ConversationAlertLevel.DEFAULT,
                -> NotificationManager.IMPORTANCE_HIGH
            }
        val channelNameRes =
            when (alertLevel) {
                ConversationAlertLevel.HIGH_PRIORITY -> R.string.notification_channel_thread_high_priority_name
                ConversationAlertLevel.SILENT -> R.string.notification_channel_thread_silent_name
                else -> R.string.notification_channel_thread_custom_name
            }
        return NotificationChannel(
            channelId,
            context.getString(channelNameRes),
            importance,
        ).apply {
            description = context.getString(R.string.notification_channel_thread_custom_description)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setAllowBubbles(alertLevel != ConversationAlertLevel.MUTED)
            }
            if (previousChannel != null) {
                copyPreservedOverridesFromPreviousChannel(
                    target = this,
                    previous = previousChannel,
                    targetAlertLevel = alertLevel,
                    preference = preference,
                )
            }
            applyChannelAlertBehavior(this, alertLevel, preference)
        }
    }

    private fun copyPreservedOverridesFromPreviousChannel(
        target: NotificationChannel,
        previous: NotificationChannel,
        targetAlertLevel: ConversationAlertLevel,
        preference: ConversationNotificationPreferenceEntity,
    ) {
        val targetIsAudible =
            targetAlertLevel != ConversationAlertLevel.SILENT &&
                targetAlertLevel != ConversationAlertLevel.MUTED
        if (targetIsAudible && PerThreadNotificationChannelManager.isAudibleChannel(previous)) {
            if (preference.soundUri.isNullOrBlank() && previous.sound != null) {
                target.setSound(previous.sound, previous.audioAttributes)
            }
            if (!preference.bypassDnd && previous.canBypassDnd()) {
                target.setBypassDnd(true)
            }
            target.enableLights(previous.shouldShowLights())
            if (previous.shouldShowLights()) {
                target.lightColor = previous.lightColor
            }
        }
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            targetAlertLevel != ConversationAlertLevel.MUTED &&
            previous.importance != NotificationManager.IMPORTANCE_NONE
        ) {
            target.setAllowBubbles(previous.canBubble())
        }
    }

    private fun applyChannelAlertBehavior(
        channel: NotificationChannel,
        alertLevel: ConversationAlertLevel,
        preference: ConversationNotificationPreferenceEntity,
    ) {
        if (alertLevel == ConversationAlertLevel.SILENT || alertLevel == ConversationAlertLevel.MUTED) {
            channel.setSound(null, null)
            channel.setVibrationPattern(null)
            channel.enableVibration(false)
            return
        }
        preference.soundUri?.trim()?.takeIf { it.isNotEmpty() }?.let { uriString ->
            val audioAttributes =
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            channel.setSound(uriString.toUri(), audioAttributes)
        }
        when (val vibrationPattern = preference.resolvedVibrationPattern()) {
            ConversationVibrationPattern.SHORT,
            ConversationVibrationPattern.LONG,
            -> {
                channel.enableVibration(true)
                channel.setVibrationPattern(PerThreadNotificationChannelManager.vibrationTimingsForPattern(vibrationPattern))
            }
            ConversationVibrationPattern.OFF -> {
                channel.setVibrationPattern(null)
                channel.enableVibration(false)
            }
            ConversationVibrationPattern.DEFAULT -> {
                preference.vibrationEnabled?.let(channel::enableVibration)
            }
        }
        if (preference.bypassDnd) {
            channel.setBypassDnd(true)
        }
    }
}
