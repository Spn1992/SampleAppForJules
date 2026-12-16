package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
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
interface ThreadTriageStateDao {
    @Query("SELECT * FROM thread_triage_state")
    fun observeAll(): Flow<List<ThreadTriageStateEntity>>

    @Query("SELECT * FROM thread_triage_state")
    suspend fun getAll(): List<ThreadTriageStateEntity>

    @Query("SELECT * FROM thread_triage_state WHERE thread_key = :threadKey LIMIT 1")
    suspend fun getByThreadKey(threadKey: String): ThreadTriageStateEntity?

    @Upsert
    suspend fun upsert(entity: ThreadTriageStateEntity)

    @Upsert
    suspend fun upsertAll(entities: List<ThreadTriageStateEntity>)

    @Query("DELETE FROM thread_triage_state WHERE thread_key = :threadKey")
    suspend fun deleteByThreadKey(threadKey: String)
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
            val existing = appMetadataDao.getByKey(KEY_SWIPE_LEFT_ACTION)
            appMetadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = KEY_SWIPE_LEFT_ACTION,
                    metadataValue = action.name,
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
        }

        suspend fun setRightSwipeAction(
            action: InboxSwipeAction,
            nowMillis: Long = System.currentTimeMillis(),
        ) {
            val existing = appMetadataDao.getByKey(KEY_SWIPE_RIGHT_ACTION)
            appMetadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = KEY_SWIPE_RIGHT_ACTION,
                    metadataValue = action.name,
                    createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
        }

        companion object {
            const val KEY_SWIPE_LEFT_ACTION = "inbox_swipe_left_action"
            const val KEY_SWIPE_RIGHT_ACTION = "inbox_swipe_right_action"
        }
    }
