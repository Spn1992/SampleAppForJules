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
interface TrustedSenderDao {
    @Query("SELECT * FROM trusted_senders ORDER BY created_at_epoch_millis DESC")
    fun observeAll(): Flow<List<TrustedSenderEntity>>

    @Query("SELECT * FROM trusted_senders ORDER BY created_at_epoch_millis DESC")
    suspend fun getAll(): List<TrustedSenderEntity>

    @Upsert
    suspend fun upsert(entity: TrustedSenderEntity)

    @Query("DELETE FROM trusted_senders WHERE normalized_address = :normalizedAddress")
    suspend fun deleteByNormalizedAddress(normalizedAddress: String): Int

    @Query("DELETE FROM trusted_senders WHERE trusted_id = :trustedId")
    suspend fun deleteById(trustedId: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM trusted_senders WHERE normalized_address = :normalizedAddress LIMIT 1)")
    suspend fun existsByNormalizedAddress(normalizedAddress: String): Boolean
}
