package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Encrypted Room entity persisting user lifecycle state, optional EMI remaining installment
 * countdowns, and recurring cadence/kind overrides inside SQLCipher
 * (`passbook_recurring_commitments`).
 *
 * Cleared automatically during full app data erasure (`database.clearAllTables()`).
 */
@Entity(
    tableName = "passbook_recurring_commitments",
    indices = [
        Index(value = ["lifecycle_state"]),
        Index(value = ["updated_at_epoch_millis"]),
    ],
)
data class PassbookRecurringCommitmentEntity(
    @PrimaryKey
    @ColumnInfo(name = "merchant_key")
    val merchantKey: String,
    @ColumnInfo(name = "lifecycle_state")
    val lifecycleState: String,
    @ColumnInfo(name = "remaining_installments")
    val remainingInstallments: Int? = null,
    @ColumnInfo(name = "cadence_override")
    val cadenceOverride: String? = null,
    @ColumnInfo(name = "commitment_kind_override")
    val commitmentKindOverride: String? = null,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Dao
interface PassbookRecurringCommitmentDao {
    @Query("SELECT * FROM passbook_recurring_commitments ORDER BY updated_at_epoch_millis DESC, merchant_key ASC")
    fun observeAll(): Flow<List<PassbookRecurringCommitmentEntity>>

    @Query("SELECT * FROM passbook_recurring_commitments ORDER BY updated_at_epoch_millis DESC, merchant_key ASC")
    suspend fun getAllSnapshot(): List<PassbookRecurringCommitmentEntity>

    @Query("SELECT * FROM passbook_recurring_commitments WHERE merchant_key = :merchantKey LIMIT 1")
    suspend fun getByMerchantKey(merchantKey: String): PassbookRecurringCommitmentEntity?

    suspend fun getByMerchantKeys(merchantKeys: List<String>): List<PassbookRecurringCommitmentEntity> {
        if (merchantKeys.isEmpty()) return emptyList()
        val targets = merchantKeys.toSet()
        return getAllSnapshot().filter { it.merchantKey in targets }
    }

    @Upsert
    suspend fun upsert(entity: PassbookRecurringCommitmentEntity)

    @Upsert
    suspend fun upsertAll(entities: List<PassbookRecurringCommitmentEntity>)

    @Query("DELETE FROM passbook_recurring_commitments WHERE merchant_key = :merchantKey")
    suspend fun deleteByMerchantKey(merchantKey: String)

    @Query("DELETE FROM passbook_recurring_commitments")
    suspend fun clearAll()
}

@Dao
internal interface RoomPassbookRecurringCommitmentDao : PassbookRecurringCommitmentDao {
    @Query("SELECT * FROM passbook_recurring_commitments WHERE merchant_key IN (:merchantKeys)")
    suspend fun getByMerchantKeysChunk(merchantKeys: List<String>): List<PassbookRecurringCommitmentEntity>

    override suspend fun getByMerchantKeys(merchantKeys: List<String>): List<PassbookRecurringCommitmentEntity> {
        val distinctKeys = merchantKeys.distinct()
        if (distinctKeys.isEmpty()) return emptyList()
        if (distinctKeys.size <= RECURRING_COMMITMENT_LOOKUP_CHUNK_SIZE) {
            return getByMerchantKeysChunk(distinctKeys)
        }
        return distinctKeys.chunked(RECURRING_COMMITMENT_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getByMerchantKeysChunk(chunk)
        }
    }
}

private const val RECURRING_COMMITMENT_LOOKUP_CHUNK_SIZE = 200
