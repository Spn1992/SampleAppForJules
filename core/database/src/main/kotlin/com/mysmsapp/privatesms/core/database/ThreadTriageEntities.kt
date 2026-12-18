package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypted on-device thread triage metadata stored in `PrivateSmsDatabase` (SQLCipher).
 * Never mutates or deletes `TelephonyProvider` rows (`SPEC.md` Section 4 Golden Rule).
 */
@Entity(
    tableName = "thread_triage_state",
    indices = [
        Index(value = ["is_pinned"]),
        Index(value = ["is_starred"]),
        Index(value = ["is_archived"]),
        Index(value = ["is_muted"]),
        Index(value = ["updated_at_millis"]),
    ],
)
data class ThreadTriageStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "thread_key")
    val threadKey: String,
    @ColumnInfo(name = "is_pinned")
    val isPinned: Boolean = false,
    @ColumnInfo(name = "pinned_at_millis")
    val pinnedAtMillis: Long = 0L,
    @ColumnInfo(name = "is_starred")
    val isStarred: Boolean = false,
    @ColumnInfo(name = "is_archived")
    val isArchived: Boolean = false,
    @ColumnInfo(name = "is_muted", defaultValue = "0")
    val isMuted: Boolean = false,
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long = 0L,
)

@Dao
@Suppress("TooManyFunctions")
interface ThreadTriageStateDao {
    @Query("SELECT * FROM thread_triage_state")
    fun observeAll(): Flow<List<ThreadTriageStateEntity>>

    @Query("SELECT * FROM thread_triage_state")
    suspend fun getAll(): List<ThreadTriageStateEntity>

    @Query("SELECT * FROM thread_triage_state WHERE is_muted = 1")
    suspend fun getMutedStates(): List<ThreadTriageStateEntity>

    @Query(
        """
        SELECT * FROM thread_triage_state
        WHERE is_muted = 1
        ORDER BY updated_at_millis DESC
        LIMIT :limit
        """,
    )
    suspend fun getMutedStatesBounded(limit: Int = DEFAULT_PAGE_LIMIT): List<ThreadTriageStateEntity>

    @Query(
        """
        SELECT * FROM thread_triage_state
        WHERE is_muted = 1
          AND LOWER(thread_key) NOT LIKE 'thread:%'
        ORDER BY updated_at_millis DESC
        LIMIT :limit
        """,
    )
    suspend fun getMutedSenderStatesBounded(limit: Int = DEFAULT_PAGE_LIMIT): List<ThreadTriageStateEntity>

    @Query("SELECT * FROM thread_triage_state WHERE thread_key = :threadKey LIMIT 1")
    suspend fun getByThreadKey(threadKey: String): ThreadTriageStateEntity?

    @Query("SELECT * FROM thread_triage_state WHERE thread_key IN (:threadKeys)")
    suspend fun getByThreadKeysChunk(threadKeys: List<String>): List<ThreadTriageStateEntity>

    suspend fun getByThreadKeys(threadKeys: List<String>): List<ThreadTriageStateEntity> {
        if (threadKeys.isEmpty()) return emptyList()
        val distinctKeys = threadKeys.distinct()
        if (distinctKeys.size <= BATCH_CHUNK_SIZE) {
            return getByThreadKeysChunk(distinctKeys)
        }
        return distinctKeys.chunked(BATCH_CHUNK_SIZE).flatMap { chunk -> getByThreadKeysChunk(chunk) }
    }

    suspend fun getByThreadKeysMap(threadKeys: List<String>): Map<String, ThreadTriageStateEntity> =
        getByThreadKeys(threadKeys).associateBy { it.threadKey }

    @Query(
        """
        SELECT * FROM thread_triage_state
        ORDER BY updated_at_millis DESC, thread_key ASC
        LIMIT :limit OFFSET :offset
        """,
    )
    suspend fun getPage(
        limit: Int = DEFAULT_PAGE_LIMIT,
        offset: Int = 0,
    ): List<ThreadTriageStateEntity>

    @Query(
        """
        SELECT * FROM thread_triage_state
        WHERE updated_at_millis > :afterUpdatedAtMillis
        ORDER BY updated_at_millis ASC, thread_key ASC
        LIMIT :limit
        """,
    )
    suspend fun getUpdatedAfterPage(
        afterUpdatedAtMillis: Long,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ThreadTriageStateEntity>

    @Upsert
    suspend fun upsert(entity: ThreadTriageStateEntity)

    @Upsert
    suspend fun upsertAll(entities: List<ThreadTriageStateEntity>)

    @Query("DELETE FROM thread_triage_state WHERE thread_key = :threadKey")
    suspend fun deleteByThreadKey(threadKey: String)

    @Query(
        """
        UPDATE thread_triage_state
        SET is_archived = 0,
            updated_at_millis = :updatedAtMillis
        WHERE thread_key IN (:threadKeys)
          AND is_archived = 1
        """,
    )
    suspend fun clearArchivedForThreadKeysChunk(
        threadKeys: List<String>,
        updatedAtMillis: Long,
    ): Int

    @Transaction
    suspend fun clearArchivedForThreadKeys(
        threadKeys: List<String>,
        updatedAtMillis: Long,
    ): Int {
        if (threadKeys.isEmpty()) return 0
        var updatedRows = 0
        for (chunk in threadKeys.distinct().chunked(BATCH_CHUNK_SIZE)) {
            updatedRows += clearArchivedForThreadKeysChunk(chunk, updatedAtMillis)
        }
        return updatedRows
    }

    companion object {
        const val DEFAULT_PAGE_LIMIT: Int = 500
        private const val BATCH_CHUNK_SIZE: Int = 500
    }
}

data class SwipeGesturePreferences(
    val leftSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_LEFT,
    val rightSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_RIGHT,
)

/**
 * Persists user-configured left/right inbox swipe actions inside encrypted `AppMetadataDao`.
 */
@Singleton
class SwipeGesturePreferencesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        fun observePreferences(): Flow<SwipeGesturePreferences> =
            combine(
                appMetadataDao.observeByKey(KEY_SWIPE_LEFT_ACTION),
                appMetadataDao.observeByKey(KEY_SWIPE_RIGHT_ACTION),
            ) { leftEntity, rightEntity ->
                SwipeGesturePreferences(
                    leftSwipeAction =
                        InboxSwipeAction.fromStorageName(
                            raw = leftEntity?.metadataValue,
                            defaultValue = InboxSwipeAction.DEFAULT_LEFT,
                        ),
                    rightSwipeAction =
                        InboxSwipeAction.fromStorageName(
                            raw = rightEntity?.metadataValue,
                            defaultValue = InboxSwipeAction.DEFAULT_RIGHT,
                        ),
                )
            }

        suspend fun getPreferences(): SwipeGesturePreferences {
            val left = appMetadataDao.getByKey(KEY_SWIPE_LEFT_ACTION)?.metadataValue
            val right = appMetadataDao.getByKey(KEY_SWIPE_RIGHT_ACTION)?.metadataValue
            return SwipeGesturePreferences(
                leftSwipeAction = InboxSwipeAction.fromStorageName(left, InboxSwipeAction.DEFAULT_LEFT),
                rightSwipeAction = InboxSwipeAction.fromStorageName(right, InboxSwipeAction.DEFAULT_RIGHT),
            )
        }

        suspend fun setLeftSwipeAction(
            action: InboxSwipeAction,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_SWIPE_LEFT_ACTION,
                value = action.name,
                nowMillis = nowMillis,
            )
        }

        suspend fun setRightSwipeAction(
            action: InboxSwipeAction,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            appMetadataDao.upsertValue(
                key = KEY_SWIPE_RIGHT_ACTION,
                value = action.name,
                nowMillis = nowMillis,
            )
        }

        companion object {
            const val KEY_SWIPE_LEFT_ACTION = "inbox_swipe_left_action"
            const val KEY_SWIPE_RIGHT_ACTION = "inbox_swipe_right_action"
        }
    }
