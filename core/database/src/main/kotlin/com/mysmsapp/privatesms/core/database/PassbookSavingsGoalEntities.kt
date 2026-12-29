package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Encrypted Room entity persisting target-based Passbook savings goals inside SQLCipher
 * (`passbook_savings_goals`).
 *
 * Cleared automatically during full app data erasure (`database.clearAllTables()`).
 */
@Entity(
    tableName = "passbook_savings_goals",
    indices = [
        Index(value = ["is_archived", "updated_at_epoch_millis"]),
        Index(value = ["target_date_epoch_millis"]),
    ],
)
data class PassbookSavingsGoalEntity(
    @PrimaryKey
    @ColumnInfo(name = "goal_id")
    val goalId: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "target_amount_paise")
    val targetAmountPaise: Long,
    @ColumnInfo(name = "currency_code", defaultValue = "'INR'")
    val currencyCode: String = "INR",
    @ColumnInfo(name = "target_date_epoch_millis")
    val targetDateEpochMillis: Long? = null,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "is_archived", defaultValue = "0")
    val isArchived: Boolean = false,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

/**
 * Encrypted Room entity persisting individual contributions (positive) or withdrawals (negative)
 * toward a [PassbookSavingsGoalEntity] inside SQLCipher (`passbook_savings_goal_contributions`).
 *
 * Cascades automatically when the parent goal is deleted (`ON DELETE CASCADE`).
 */
@Entity(
    tableName = "passbook_savings_goal_contributions",
    foreignKeys = [
        ForeignKey(
            entity = PassbookSavingsGoalEntity::class,
            parentColumns = ["goal_id"],
            childColumns = ["goal_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["goal_id", "occurred_at_epoch_millis"]),
        Index(value = ["updated_at_epoch_millis"]),
    ],
)
data class PassbookSavingsGoalContributionEntity(
    @PrimaryKey
    @ColumnInfo(name = "contribution_id")
    val contributionId: String,
    @ColumnInfo(name = "goal_id")
    val goalId: String,
    @ColumnInfo(name = "amount_paise")
    val amountPaise: Long,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "occurred_at_epoch_millis")
    val occurredAtEpochMillis: Long,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

/**
 * Encrypted Room entity persisting normalized links between a [PassbookSavingsGoalEntity] and
 * SMS-derived accounts (`SMS_ACCOUNT`), manual asset accounts (`MANUAL_ACCOUNT`), or transaction
 * tags (`TAG_RULE`) inside SQLCipher (`passbook_savings_goal_links`).
 *
 * Cascades automatically when the parent goal is deleted (`ON DELETE CASCADE`).
 */
@Entity(
    tableName = "passbook_savings_goal_links",
    foreignKeys = [
        ForeignKey(
            entity = PassbookSavingsGoalEntity::class,
            parentColumns = ["goal_id"],
            childColumns = ["goal_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["goal_id", "link_type", "target_id"], unique = true),
        Index(value = ["link_type", "target_id"]),
        Index(value = ["updated_at_epoch_millis"]),
    ],
)
data class PassbookSavingsGoalLinkEntity(
    @PrimaryKey
    @ColumnInfo(name = "link_id")
    val linkId: String,
    @ColumnInfo(name = "goal_id")
    val goalId: String,
    @ColumnInfo(name = "link_type")
    val linkType: String,
    @ColumnInfo(name = "target_id")
    val targetId: String,
    @ColumnInfo(name = "allocation_cap_paise")
    val allocationCapPaise: Long? = null,
    @ColumnInfo(name = "allocation_percent_bps")
    val allocationPercentBps: Int? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Dao
@Suppress("TooManyFunctions")
interface PassbookSavingsGoalDao {
    @Query("SELECT * FROM passbook_savings_goals ORDER BY is_archived ASC, updated_at_epoch_millis DESC, goal_id ASC")
    fun observeAllGoals(): Flow<List<PassbookSavingsGoalEntity>>

    @Query("SELECT * FROM passbook_savings_goals ORDER BY is_archived ASC, updated_at_epoch_millis DESC, goal_id ASC")
    suspend fun getAllGoalsSnapshot(): List<PassbookSavingsGoalEntity>

    suspend fun getGoalsByIds(goalIds: List<String>): List<PassbookSavingsGoalEntity> {
        if (goalIds.isEmpty()) return emptyList()
        val targets = goalIds.toSet()
        return getAllGoalsSnapshot().filter { it.goalId in targets }
    }

    suspend fun getExistingGoalIds(goalIds: List<String>): List<String> = getGoalsByIds(goalIds).map { it.goalId }

    @Upsert
    suspend fun upsertGoal(entity: PassbookSavingsGoalEntity)

    @Upsert
    suspend fun upsertGoals(entities: List<PassbookSavingsGoalEntity>)

    @Query("DELETE FROM passbook_savings_goals WHERE goal_id = :goalId")
    suspend fun deleteGoalById(goalId: String)

    @Query(
        "SELECT * FROM passbook_savings_goal_contributions " +
            "ORDER BY occurred_at_epoch_millis DESC, updated_at_epoch_millis DESC, contribution_id ASC",
    )
    fun observeAllContributions(): Flow<List<PassbookSavingsGoalContributionEntity>>

    @Query(
        "SELECT * FROM passbook_savings_goal_contributions " +
            "ORDER BY occurred_at_epoch_millis DESC, updated_at_epoch_millis DESC, contribution_id ASC",
    )
    suspend fun getAllContributionsSnapshot(): List<PassbookSavingsGoalContributionEntity>

    @Upsert
    suspend fun upsertContribution(entity: PassbookSavingsGoalContributionEntity)

    @Upsert
    suspend fun upsertContributions(entities: List<PassbookSavingsGoalContributionEntity>)

    @Query("DELETE FROM passbook_savings_goal_contributions WHERE contribution_id = :contributionId")
    suspend fun deleteContributionById(contributionId: String)

    suspend fun getContributionsByIds(contributionIds: List<String>): List<PassbookSavingsGoalContributionEntity> {
        if (contributionIds.isEmpty()) return emptyList()
        val targets = contributionIds.toSet()
        return getAllContributionsSnapshot().filter { it.contributionId in targets }
    }

    @Query(
        "SELECT * FROM passbook_savings_goal_links " +
            "ORDER BY goal_id ASC, link_type ASC, target_id ASC, link_id ASC",
    )
    fun observeAllLinks(): Flow<List<PassbookSavingsGoalLinkEntity>>

    @Query(
        "SELECT * FROM passbook_savings_goal_links " +
            "ORDER BY goal_id ASC, link_type ASC, target_id ASC, link_id ASC",
    )
    suspend fun getAllLinksSnapshot(): List<PassbookSavingsGoalLinkEntity>

    suspend fun getLinksByGoalIds(goalIds: List<String>): List<PassbookSavingsGoalLinkEntity> {
        if (goalIds.isEmpty()) return emptyList()
        val targets = goalIds.toSet()
        return getAllLinksSnapshot().filter { it.goalId in targets }
    }

    @Upsert
    suspend fun upsertLinks(entities: List<PassbookSavingsGoalLinkEntity>)

    @Query("DELETE FROM passbook_savings_goal_links WHERE goal_id = :goalId")
    suspend fun deleteLinksByGoalId(goalId: String)

    @Transaction
    suspend fun replaceLinksForGoal(
        goalId: String,
        links: List<PassbookSavingsGoalLinkEntity>,
    ) {
        deleteLinksByGoalId(goalId)
        if (links.isNotEmpty()) {
            upsertLinks(links)
        }
    }

    @Transaction
    suspend fun upsertGoalWithLinks(
        goal: PassbookSavingsGoalEntity,
        links: List<PassbookSavingsGoalLinkEntity>,
    ) {
        upsertGoal(goal)
        deleteLinksByGoalId(goal.goalId)
        if (links.isNotEmpty()) {
            upsertLinks(links)
        }
    }
}

@Dao
@Suppress("TooManyFunctions")
internal interface RoomPassbookSavingsGoalDao : PassbookSavingsGoalDao {
    @Query("SELECT * FROM passbook_savings_goals WHERE goal_id IN (:goalIds)")
    suspend fun getGoalsByIdsChunk(goalIds: List<String>): List<PassbookSavingsGoalEntity>

    override suspend fun getGoalsByIds(goalIds: List<String>): List<PassbookSavingsGoalEntity> {
        val distinctIds = goalIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= SAVINGS_GOAL_LOOKUP_CHUNK_SIZE) {
            return getGoalsByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(SAVINGS_GOAL_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getGoalsByIdsChunk(chunk)
        }
    }

    @Query("SELECT goal_id FROM passbook_savings_goals WHERE goal_id IN (:goalIds)")
    suspend fun getExistingGoalIdsChunk(goalIds: List<String>): List<String>

    override suspend fun getExistingGoalIds(goalIds: List<String>): List<String> {
        val distinctIds = goalIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= SAVINGS_GOAL_LOOKUP_CHUNK_SIZE) {
            return getExistingGoalIdsChunk(distinctIds)
        }
        return distinctIds.chunked(SAVINGS_GOAL_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getExistingGoalIdsChunk(chunk)
        }
    }

    @Query("SELECT * FROM passbook_savings_goal_contributions WHERE contribution_id IN (:contributionIds)")
    suspend fun getContributionsByIdsChunk(contributionIds: List<String>): List<PassbookSavingsGoalContributionEntity>

    override suspend fun getContributionsByIds(contributionIds: List<String>): List<PassbookSavingsGoalContributionEntity> {
        val distinctIds = contributionIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= SAVINGS_GOAL_LOOKUP_CHUNK_SIZE) {
            return getContributionsByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(SAVINGS_GOAL_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getContributionsByIdsChunk(chunk)
        }
    }

    @Query("SELECT * FROM passbook_savings_goal_links WHERE goal_id IN (:goalIds)")
    suspend fun getLinksByGoalIdsChunk(goalIds: List<String>): List<PassbookSavingsGoalLinkEntity>

    override suspend fun getLinksByGoalIds(goalIds: List<String>): List<PassbookSavingsGoalLinkEntity> {
        val distinctIds = goalIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= SAVINGS_GOAL_LOOKUP_CHUNK_SIZE) {
            return getLinksByGoalIdsChunk(distinctIds)
        }
        return distinctIds.chunked(SAVINGS_GOAL_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getLinksByGoalIdsChunk(chunk)
        }
    }
}

private const val SAVINGS_GOAL_LOOKUP_CHUNK_SIZE = 200
