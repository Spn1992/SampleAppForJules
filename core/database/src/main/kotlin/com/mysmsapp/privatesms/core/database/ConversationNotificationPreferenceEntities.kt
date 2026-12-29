package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import java.util.Locale

/**
 * Per-conversation notification alert level override persisted in SQLCipher.
 */
enum class ConversationAlertLevel {
    /** Inherit the category notification channel and default alert behavior. */
    DEFAULT,

    /** Deliver with high importance (sound/heads-up) on a dedicated per-thread channel. */
    HIGH_PRIORITY,

    /** Deliver silently in the notification shade (no sound or vibration). */
    SILENT,

    /** Suppress incoming notifications completely for this conversation. */
    MUTED,
    ;

    companion object {
        fun fromStorageValue(raw: String?): ConversationAlertLevel {
            val normalized = raw?.trim()?.uppercase(Locale.ROOT) ?: return DEFAULT
            return entries.firstOrNull { it.name == normalized } ?: DEFAULT
        }
    }
}

/**
 * Per-conversation notification vibration pattern override persisted in SQLCipher.
 */
enum class ConversationVibrationPattern {
    /** Follow the device/category default vibration behavior. */
    DEFAULT,

    /** Short two-pulse vibration pattern (`[0, 100, 100, 100]`). */
    SHORT,

    /** Long single-pulse vibration pattern (`[0, 1000]`). */
    LONG,

    /** Disable vibration on this conversation's notification channel. */
    OFF,
    ;

    companion object {
        fun fromStorageValue(raw: String?): ConversationVibrationPattern {
            val normalized = raw?.trim()?.uppercase(Locale.ROOT) ?: return DEFAULT
            return entries.firstOrNull { it.name == normalized } ?: DEFAULT
        }
    }
}

/**
 * Encrypted per-conversation notification preference row stored in `PrivateSmsDatabase` (SQLCipher).
 *
 * Keyed by canonical [threadKey] (`"thread:<id>"` or `"sender:<normalized>"`), matching
 * [ThreadTriageStateEntity.threadKey]. Cleared automatically on full app data erasure.
 */
@Entity(
    tableName = "conversation_notification_preferences",
    indices = [
        Index(value = ["is_muted"]),
        Index(value = ["alert_level"]),
        Index(value = ["updated_at_epoch_millis"]),
        Index(value = ["muted_until_epoch_millis"]),
    ],
)
data class ConversationNotificationPreferenceEntity(
    @PrimaryKey
    @ColumnInfo(name = "thread_key")
    val threadKey: String,
    @ColumnInfo(name = "alert_level", defaultValue = "'DEFAULT'")
    val alertLevel: String = ConversationAlertLevel.DEFAULT.name,
    @ColumnInfo(name = "is_muted", defaultValue = "0")
    val isMuted: Boolean = false,
    @ColumnInfo(name = "sound_uri")
    val soundUri: String? = null,
    @ColumnInfo(name = "vibration_enabled")
    val vibrationEnabled: Boolean? = null,
    @ColumnInfo(name = "bypass_dnd", defaultValue = "0")
    val bypassDnd: Boolean = false,
    @ColumnInfo(name = "custom_channel_id")
    val customChannelId: String? = null,
    @ColumnInfo(name = "updated_at_epoch_millis", defaultValue = "0")
    val updatedAtEpochMillis: Long = 0L,
    @ColumnInfo(name = "muted_until_epoch_millis")
    val mutedUntilEpochMillis: Long? = null,
    @ColumnInfo(name = "vibration_pattern")
    val vibrationPattern: String? = null,
) {
    fun isTimedMuteExpired(nowMillis: Long): Boolean = mutedUntilEpochMillis != null && mutedUntilEpochMillis <= nowMillis

    fun isEffectivelyMutedAt(nowMillis: Long): Boolean {
        val until = mutedUntilEpochMillis
        if (until != null) {
            return until > nowMillis
        }
        return isMuted || ConversationAlertLevel.fromStorageValue(alertLevel) == ConversationAlertLevel.MUTED
    }

    fun resolvedAlertLevel(): ConversationAlertLevel =
        if (isMuted) {
            ConversationAlertLevel.MUTED
        } else {
            ConversationAlertLevel.fromStorageValue(alertLevel)
        }

    fun resolvedVibrationPattern(): ConversationVibrationPattern = ConversationVibrationPattern.fromStorageValue(vibrationPattern)

    fun isEffectivelyMuted(): Boolean = isMuted || resolvedAlertLevel() == ConversationAlertLevel.MUTED

    fun hasCustomChannelOverrides(): Boolean =
        !isEffectivelyMuted() &&
            (
                resolvedAlertLevel() != ConversationAlertLevel.DEFAULT ||
                    !soundUri.isNullOrBlank() ||
                    vibrationEnabled != null ||
                    resolvedVibrationPattern() != ConversationVibrationPattern.DEFAULT ||
                    bypassDnd
            )
}

@Dao
interface ConversationNotificationPreferenceDao {
    @Query("SELECT * FROM conversation_notification_preferences")
    suspend fun getAll(): List<ConversationNotificationPreferenceEntity>

    @Query("SELECT * FROM conversation_notification_preferences WHERE thread_key = :threadKey LIMIT 1")
    suspend fun getByThreadKey(threadKey: String): ConversationNotificationPreferenceEntity?

    @Query("SELECT * FROM conversation_notification_preferences WHERE thread_key IN (:threadKeys)")
    suspend fun getByThreadKeysChunk(threadKeys: List<String>): List<ConversationNotificationPreferenceEntity>

    suspend fun getByThreadKeys(threadKeys: List<String>): List<ConversationNotificationPreferenceEntity> {
        if (threadKeys.isEmpty()) return emptyList()
        val distinctKeys = threadKeys.distinct()
        if (distinctKeys.size <= SQLITE_IN_CHUNK_SIZE) {
            return getByThreadKeysChunk(distinctKeys)
        }
        return distinctKeys.chunked(SQLITE_IN_CHUNK_SIZE).flatMap { chunk -> getByThreadKeysChunk(chunk) }
    }

    @Query(
        """
        SELECT * FROM conversation_notification_preferences
        ORDER BY updated_at_epoch_millis DESC
        LIMIT :limit
        """,
    )
    fun observeAll(limit: Int = DEFAULT_PAGE_LIMIT): Flow<List<ConversationNotificationPreferenceEntity>>

    @Upsert
    suspend fun upsert(entity: ConversationNotificationPreferenceEntity)

    @Upsert
    suspend fun upsertAll(entities: List<ConversationNotificationPreferenceEntity>)

    @Query("DELETE FROM conversation_notification_preferences WHERE thread_key IN (:threadKeys)")
    suspend fun deleteByThreadKeysChunk(threadKeys: List<String>): Int

    @Transaction
    suspend fun deleteByThreadKeys(threadKeys: List<String>): Int {
        if (threadKeys.isEmpty()) return 0
        var deletedRows = 0
        for (chunk in threadKeys.distinct().chunked(SQLITE_IN_CHUNK_SIZE)) {
            deletedRows += deleteByThreadKeysChunk(chunk)
        }
        return deletedRows
    }

    companion object {
        const val DEFAULT_PAGE_LIMIT: Int = 500
        private const val SQLITE_IN_CHUNK_SIZE: Int = 500
    }
}
