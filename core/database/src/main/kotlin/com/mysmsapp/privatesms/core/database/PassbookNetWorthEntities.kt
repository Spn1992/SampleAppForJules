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
 * Encrypted Room entity persisting offline manual asset and liability accounts inside SQLCipher
 * (`passbook_manual_accounts`).
 *
 * Kept strictly isolated from SMS-derived `financial_accounts` to preserve Golden Message Safety.
 * Cleared automatically during full app data erasure (`database.clearAllTables()`).
 */
@Entity(
    tableName = "passbook_manual_accounts",
    indices = [
        Index(value = ["is_hidden", "side", "updated_at_epoch_millis"]),
        Index(value = ["updated_at_epoch_millis"]),
    ],
)
data class PassbookManualAccountEntity(
    @PrimaryKey
    @ColumnInfo(name = "account_id")
    val accountId: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "side")
    val side: String,
    @ColumnInfo(name = "category")
    val category: String,
    @ColumnInfo(name = "current_balance_paise")
    val currentBalancePaise: Long,
    @ColumnInfo(name = "currency_code", defaultValue = "'INR'")
    val currencyCode: String = "INR",
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "is_hidden", defaultValue = "0")
    val isHidden: Boolean = false,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

/**
 * Encrypted Room entity persisting monthly point-in-time net worth snapshots inside SQLCipher
 * (`passbook_net_worth_snapshots`).
 *
 * One row per calendar month (`month_key` formatted `YYYY-MM`). Cleared automatically during full
 * app data erasure (`database.clearAllTables()`).
 */
@Entity(
    tableName = "passbook_net_worth_snapshots",
    indices = [
        Index(value = ["month_key"], unique = true),
        Index(value = ["captured_at_epoch_millis"]),
    ],
)
data class PassbookNetWorthSnapshotEntity(
    @PrimaryKey
    @ColumnInfo(name = "snapshot_id")
    val snapshotId: String,
    @ColumnInfo(name = "month_key")
    val monthKey: String,
    @ColumnInfo(name = "liquid_assets_paise")
    val liquidAssetsPaise: Long,
    @ColumnInfo(name = "manual_assets_paise")
    val manualAssetsPaise: Long,
    @ColumnInfo(name = "card_dues_paise")
    val cardDuesPaise: Long,
    @ColumnInfo(name = "manual_liabilities_paise")
    val manualLiabilitiesPaise: Long,
    @ColumnInfo(name = "net_worth_paise")
    val netWorthPaise: Long,
    @ColumnInfo(name = "captured_at_epoch_millis")
    val capturedAtEpochMillis: Long,
)

@Dao
interface PassbookNetWorthDao {
    @Query(
        "SELECT * FROM passbook_manual_accounts " +
            "ORDER BY is_hidden ASC, side ASC, updated_at_epoch_millis DESC, account_id ASC",
    )
    fun observeAllManualAccounts(): Flow<List<PassbookManualAccountEntity>>

    @Query(
        "SELECT * FROM passbook_manual_accounts " +
            "ORDER BY is_hidden ASC, side ASC, updated_at_epoch_millis DESC, account_id ASC",
    )
    suspend fun getAllManualAccountsSnapshot(): List<PassbookManualAccountEntity>

    @Upsert
    suspend fun upsertManualAccount(entity: PassbookManualAccountEntity)

    @Upsert
    suspend fun upsertManualAccounts(entities: List<PassbookManualAccountEntity>)

    @Query("DELETE FROM passbook_manual_accounts WHERE account_id = :accountId")
    suspend fun deleteManualAccountById(accountId: String)

    @Query("SELECT * FROM passbook_net_worth_snapshots ORDER BY month_key ASC")
    fun observeAllSnapshots(): Flow<List<PassbookNetWorthSnapshotEntity>>

    @Query("SELECT * FROM passbook_net_worth_snapshots ORDER BY month_key ASC")
    suspend fun getAllSnapshotsSnapshot(): List<PassbookNetWorthSnapshotEntity>

    @Upsert
    suspend fun upsertSnapshot(entity: PassbookNetWorthSnapshotEntity)

    @Upsert
    suspend fun upsertSnapshots(entities: List<PassbookNetWorthSnapshotEntity>)

    @Query("DELETE FROM passbook_net_worth_snapshots WHERE snapshot_id IN (:snapshotIds)")
    suspend fun deleteSnapshotsByIds(snapshotIds: List<String>)
}
