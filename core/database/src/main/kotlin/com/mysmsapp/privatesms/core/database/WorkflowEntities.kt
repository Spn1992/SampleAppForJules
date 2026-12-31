package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

enum class BlockRuleType(
    val displayLabel: String,
) {
    SENDER("Sender"),
    HEADER("Header"),
    PREFIX("Prefix"),
    KEYWORD("Keyword"),
}

@Entity(
    tableName = "block_rules",
    indices = [
        Index(value = ["rule_type", "normalized_pattern"], unique = true),
        Index(value = ["created_at_epoch_millis"]),
    ],
)
data class BlockRuleEntity(
    @PrimaryKey
    @ColumnInfo(name = "rule_id")
    val ruleId: String,
    @ColumnInfo(name = "rule_type")
    val ruleType: String,
    @ColumnInfo(name = "pattern")
    val pattern: String,
    @ColumnInfo(name = "normalized_pattern")
    val normalizedPattern: String,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "is_enabled", defaultValue = "1")
    val isEnabled: Boolean = true,
)

@Entity(
    tableName = "custom_folders",
    indices = [
        Index(value = ["normalized_name"], unique = true),
        Index(value = ["updated_at_epoch_millis"]),
    ],
)
data class CustomFolderEntity(
    @PrimaryKey
    @ColumnInfo(name = "folder_id")
    val folderId: String,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "normalized_name")
    val normalizedName: String,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "icon_key")
    val iconKey: String? = null,
    @ColumnInfo(name = "accent_color_key")
    val accentColorKey: String? = null,
    @ColumnInfo(name = "sort_order", defaultValue = "0")
    val sortOrder: Int = 0,
)

@Entity(
    tableName = "recent_search_queries",
    indices = [
        Index(value = ["last_used_epoch_millis"]),
    ],
)
data class RecentSearchQueryEntity(
    @PrimaryKey
    @ColumnInfo(name = "normalized_query")
    val normalizedQuery: String,
    @ColumnInfo(name = "query_text")
    val queryText: String,
    @ColumnInfo(name = "last_used_epoch_millis")
    val lastUsedEpochMillis: Long,
)

@Dao
@Suppress("TooManyFunctions")
interface BlockRuleDao {
    @Query("SELECT * FROM block_rules ORDER BY created_at_epoch_millis DESC")
    fun observeAllRules(): Flow<List<BlockRuleEntity>>

    @Query("SELECT * FROM block_rules ORDER BY created_at_epoch_millis DESC")
    suspend fun getAllRules(): List<BlockRuleEntity>

    @Query("SELECT * FROM block_rules WHERE rule_type = :ruleType ORDER BY created_at_epoch_millis DESC")
    suspend fun getRulesByType(ruleType: String): List<BlockRuleEntity>

    suspend fun getRulesByTypeUnordered(ruleType: String): List<BlockRuleEntity> = getRulesByType(ruleType)

    @Query("SELECT * FROM block_rules WHERE rule_id = :ruleId LIMIT 1")
    suspend fun getRuleById(ruleId: String): BlockRuleEntity?

    @Query("SELECT * FROM block_rules WHERE rule_id IN (:ruleIds)")
    suspend fun getRulesByIdsChunk(ruleIds: List<String>): List<BlockRuleEntity>

    suspend fun getRulesByIds(ruleIds: List<String>): List<BlockRuleEntity> {
        if (ruleIds.isEmpty()) return emptyList()
        val distinctIds = ruleIds.distinct()
        if (distinctIds.size <= SQLITE_IN_CLAUSE_CHUNK_SIZE) {
            return getRulesByIdsChunk(distinctIds)
        }
        val results = ArrayList<BlockRuleEntity>(distinctIds.size)
        for (chunk in distinctIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            results.addAll(getRulesByIdsChunk(chunk))
        }
        return results
    }

    @Query(
        "UPDATE block_rules SET is_enabled = :isEnabled, updated_at_epoch_millis = :updatedAtEpochMillis " +
            "WHERE rule_id = :ruleId",
    )
    suspend fun updateRuleEnabled(
        ruleId: String,
        isEnabled: Boolean,
        updatedAtEpochMillis: Long,
    ): Int

    @Query(
        "UPDATE block_rules SET is_enabled = :isEnabled, updated_at_epoch_millis = :updatedAtEpochMillis " +
            "WHERE rule_id IN (:ruleIds)",
    )
    suspend fun updateRulesEnabledChunk(
        ruleIds: List<String>,
        isEnabled: Boolean,
        updatedAtEpochMillis: Long,
    ): Int

    suspend fun updateRulesEnabled(
        ruleIds: List<String>,
        isEnabled: Boolean,
        updatedAtEpochMillis: Long,
    ): Int {
        if (ruleIds.isEmpty()) return 0
        val distinctIds = ruleIds.distinct()
        if (distinctIds.size <= SQLITE_IN_CLAUSE_CHUNK_SIZE) {
            return updateRulesEnabledChunk(
                ruleIds = distinctIds,
                isEnabled = isEnabled,
                updatedAtEpochMillis = updatedAtEpochMillis,
            )
        }
        var updatedCount = 0
        for (chunk in distinctIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            updatedCount +=
                updateRulesEnabledChunk(
                    ruleIds = chunk,
                    isEnabled = isEnabled,
                    updatedAtEpochMillis = updatedAtEpochMillis,
                )
        }
        return updatedCount
    }

    @Query(
        "UPDATE block_rules SET rule_type = :ruleType, pattern = :pattern, " +
            "normalized_pattern = :normalizedPattern, updated_at_epoch_millis = :updatedAtEpochMillis " +
            "WHERE rule_id = :ruleId",
    )
    suspend fun updateRulePattern(
        ruleId: String,
        ruleType: String,
        pattern: String,
        normalizedPattern: String,
        updatedAtEpochMillis: Long,
    ): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRule(entity: BlockRuleEntity)

    @Transaction
    suspend fun upsertRules(entities: List<BlockRuleEntity>) {
        entities.forEach { upsertRule(it) }
    }

    @Transaction
    suspend fun insertAllIgnore(entities: List<BlockRuleEntity>) {
        if (entities.isEmpty()) return
        val existing = getAllRules()
        val existingIds = existing.mapTo(HashSet(existing.size)) { it.ruleId }
        val existingKeys = existing.mapTo(HashSet(existing.size)) { it.ruleType to it.normalizedPattern }
        entities.forEach { entity ->
            val key = entity.ruleType to entity.normalizedPattern
            if (existingIds.add(entity.ruleId) && existingKeys.add(key)) {
                upsertRule(entity)
            }
        }
    }

    @Transaction
    suspend fun upsertRulesInTransaction(entities: List<BlockRuleEntity>) {
        if (entities.isNotEmpty()) {
            upsertRules(entities)
        }
    }

    @Query("DELETE FROM block_rules WHERE rule_id = :ruleId")
    suspend fun deleteRuleById(ruleId: String)

    @Query("DELETE FROM block_rules WHERE rule_id IN (:ruleIds)")
    suspend fun deleteRulesByIdsChunk(ruleIds: List<String>): Int

    suspend fun deleteRulesByIds(ruleIds: List<String>): Int {
        if (ruleIds.isEmpty()) return 0
        val distinctIds = ruleIds.distinct()
        if (distinctIds.size <= SQLITE_IN_CLAUSE_CHUNK_SIZE) {
            return deleteRulesByIdsChunk(distinctIds)
        }
        var deletedCount = 0
        for (chunk in distinctIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deletedCount += deleteRulesByIdsChunk(chunk)
        }
        return deletedCount
    }

    @Query("DELETE FROM block_rules WHERE rule_type = :ruleType AND normalized_pattern = :normalizedPattern")
    suspend fun deleteByTypeAndPattern(
        ruleType: String,
        normalizedPattern: String,
    )
}

@Dao
@Suppress("OptionalAbstractKeyword", "TooManyFunctions")
internal interface RoomBlockRuleDao : BlockRuleDao {
    @Query("SELECT * FROM block_rules WHERE rule_type = :ruleType")
    abstract override suspend fun getRulesByTypeUnordered(ruleType: String): List<BlockRuleEntity>
}

@Dao
interface CustomFolderDao {
    @Query("SELECT * FROM custom_folders ORDER BY sort_order ASC, display_name COLLATE NOCASE ASC")
    fun observeAllFolders(): Flow<List<CustomFolderEntity>>

    @Query("SELECT * FROM custom_folders ORDER BY sort_order ASC, display_name COLLATE NOCASE ASC")
    suspend fun getAllFolders(): List<CustomFolderEntity>

    @Query("SELECT * FROM custom_folders WHERE normalized_name = :normalizedName LIMIT 1")
    suspend fun getByNormalizedName(normalizedName: String): CustomFolderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolder(entity: CustomFolderEntity)

    @Transaction
    suspend fun upsertFolders(entities: List<CustomFolderEntity>) {
        entities.forEach { upsertFolder(it) }
    }

    @Transaction
    suspend fun upsertFoldersInTransaction(entities: List<CustomFolderEntity>) {
        if (entities.isNotEmpty()) {
            upsertFolders(entities)
        }
    }

    @Query(
        "UPDATE custom_folders SET sort_order = :sortOrder, updated_at_epoch_millis = :updatedAtEpochMillis " +
            "WHERE folder_id = :folderId",
    )
    suspend fun updateSortOrder(
        folderId: String,
        sortOrder: Int,
        updatedAtEpochMillis: Long,
    ): Int

    @Transaction
    suspend fun updateSortOrders(
        orderedFolderIds: List<String>,
        updatedAtEpochMillis: Long = System.currentTimeMillis(),
    ) {
        orderedFolderIds.forEachIndexed { index, folderId ->
            updateSortOrder(
                folderId = folderId,
                sortOrder = index,
                updatedAtEpochMillis = updatedAtEpochMillis,
            )
        }
    }

    @Query("DELETE FROM custom_folders WHERE folder_id = :folderId")
    suspend fun deleteFolderById(folderId: String)
}

@Dao
interface RecentSearchQueryDao {
    @Query("SELECT * FROM recent_search_queries ORDER BY last_used_epoch_millis DESC LIMIT :limit")
    fun observeRecentQueries(limit: Int = 10): Flow<List<RecentSearchQueryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQuery(entity: RecentSearchQueryEntity)

    @Query("DELETE FROM recent_search_queries WHERE normalized_query = :normalizedQuery")
    suspend fun deleteByNormalizedQuery(normalizedQuery: String)

    @Query("DELETE FROM recent_search_queries")
    suspend fun clearAll()
}

private const val SQLITE_IN_CLAUSE_CHUNK_SIZE = 500
