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

/**
 * Persisted user allowlist entry for senders that must strictly bypass all block rules
 * (`SENDER`, `HEADER`, `PREFIX`, and `KEYWORD`).
 */
@Entity(
    tableName = "trusted_senders",
    indices = [
        Index(value = ["normalized_address"], unique = true),
        Index(value = ["created_at_epoch_millis"]),
    ],
)
data class TrustedSenderEntity(
    @PrimaryKey
    @ColumnInfo(name = "trusted_id")
    val trustedId: String,
    @ColumnInfo(name = "display_address")
    val displayAddress: String,
    @ColumnInfo(name = "normalized_address")
    val normalizedAddress: String,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Dao
@Suppress("TooManyFunctions")
interface TrustedSenderDao {
    @Query("SELECT * FROM trusted_senders ORDER BY created_at_epoch_millis DESC")
    fun observeAll(): Flow<List<TrustedSenderEntity>>

    @Query("SELECT * FROM trusted_senders ORDER BY created_at_epoch_millis DESC")
    suspend fun getAll(): List<TrustedSenderEntity>

    @Upsert
    suspend fun upsert(entity: TrustedSenderEntity)

    @Upsert
    suspend fun upsertAll(entities: List<TrustedSenderEntity>)

    @Query("DELETE FROM trusted_senders WHERE trusted_id = :trustedId")
    suspend fun deleteById(trustedId: String): Int

    @Query("DELETE FROM trusted_senders WHERE trusted_id IN (:trustedIds)")
    suspend fun deleteByIdsChunk(trustedIds: List<String>): Int

    @Transaction
    suspend fun deleteByIds(trustedIds: List<String>): Int {
        if (trustedIds.isEmpty()) return 0
        val distinctIds = trustedIds.distinct()
        if (distinctIds.size <= SQLITE_IN_CLAUSE_CHUNK_SIZE) {
            return deleteByIdsChunk(distinctIds)
        }
        var deletedRows = 0
        for (chunk in distinctIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deletedRows += deleteByIdsChunk(chunk)
        }
        return deletedRows
    }

    @Query("DELETE FROM trusted_senders")
    suspend fun deleteAll(): Int

    @Transaction
    suspend fun replaceAll(entities: List<TrustedSenderEntity>) {
        deleteAll()
        if (entities.isNotEmpty()) {
            upsertAll(entities)
        }
    }

    @Query("SELECT EXISTS(SELECT 1 FROM trusted_senders WHERE normalized_address = :normalizedAddress LIMIT 1)")
    suspend fun existsByNormalizedAddress(normalizedAddress: String): Boolean

    suspend fun getByNormalizedAddresses(normalizedAddresses: List<String>): List<TrustedSenderEntity> {
        if (normalizedAddresses.isEmpty()) return emptyList()
        val targets = normalizedAddresses.toSet()
        return getAll().filter { it.normalizedAddress in targets }
    }
}

@Dao
@Suppress("TooManyFunctions")
internal interface RoomTrustedSenderDao : TrustedSenderDao {
    @Query("SELECT * FROM trusted_senders WHERE normalized_address IN (:normalizedAddresses)")
    suspend fun getByNormalizedAddressesChunk(normalizedAddresses: List<String>): List<TrustedSenderEntity>

    override suspend fun getByNormalizedAddresses(normalizedAddresses: List<String>): List<TrustedSenderEntity> {
        val distinctAddresses = normalizedAddresses.distinct()
        if (distinctAddresses.isEmpty()) return emptyList()
        if (distinctAddresses.size <= TRUSTED_SENDER_LOOKUP_CHUNK_SIZE) {
            return getByNormalizedAddressesChunk(distinctAddresses)
        }
        return distinctAddresses.chunked(TRUSTED_SENDER_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getByNormalizedAddressesChunk(chunk)
        }
    }
}

private const val SQLITE_IN_CLAUSE_CHUNK_SIZE = 500
private const val TRUSTED_SENDER_LOOKUP_CHUNK_SIZE = 200
