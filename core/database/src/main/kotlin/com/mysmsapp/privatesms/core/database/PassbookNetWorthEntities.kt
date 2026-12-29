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
    @ColumnInfo(name = "apr_bps")
    val aprBps: Int? = null,
    @ColumnInfo(name = "minimum_monthly_payment_paise")
    val minimumMonthlyPaymentPaise: Long? = null,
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
@Suppress("TooManyFunctions")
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

    suspend fun getManualAccountsByIds(accountIds: List<String>): List<PassbookManualAccountEntity> {
        if (accountIds.isEmpty()) return emptyList()
        val targets = accountIds.toSet()
        return getAllManualAccountsSnapshot().filter { it.accountId in targets }
    }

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

    suspend fun getSnapshotsByIdsOrMonthKeys(
        snapshotIds: List<String>,
        monthKeys: List<String>,
    ): List<PassbookNetWorthSnapshotEntity> {
        if (snapshotIds.isEmpty() && monthKeys.isEmpty()) return emptyList()
        val idTargets = snapshotIds.toSet()
        val monthTargets = monthKeys.toSet()
        return getAllSnapshotsSnapshot().filter { it.snapshotId in idTargets || it.monthKey in monthTargets }
    }

    @Upsert
    suspend fun upsertSnapshot(entity: PassbookNetWorthSnapshotEntity)

    @Upsert
    suspend fun upsertSnapshots(entities: List<PassbookNetWorthSnapshotEntity>)

    @Query("DELETE FROM passbook_net_worth_snapshots WHERE snapshot_id IN (:snapshotIds)")
    suspend fun deleteSnapshotsByIds(snapshotIds: List<String>)
}

@Dao
@Suppress("TooManyFunctions")
internal interface RoomPassbookNetWorthDao : PassbookNetWorthDao {
    @Query("SELECT * FROM passbook_manual_accounts WHERE account_id IN (:accountIds)")
    suspend fun getManualAccountsByIdsChunk(accountIds: List<String>): List<PassbookManualAccountEntity>

    override suspend fun getManualAccountsByIds(accountIds: List<String>): List<PassbookManualAccountEntity> {
        val distinctIds = accountIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= NET_WORTH_LOOKUP_CHUNK_SIZE) {
            return getManualAccountsByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(NET_WORTH_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getManualAccountsByIdsChunk(chunk)
        }
    }

    @Query("SELECT * FROM passbook_net_worth_snapshots WHERE snapshot_id IN (:snapshotIds)")
    suspend fun getSnapshotsByIdsChunk(snapshotIds: List<String>): List<PassbookNetWorthSnapshotEntity>

    @Query("SELECT * FROM passbook_net_worth_snapshots WHERE month_key IN (:monthKeys)")
    suspend fun getSnapshotsByMonthKeysChunk(monthKeys: List<String>): List<PassbookNetWorthSnapshotEntity>

    override suspend fun getSnapshotsByIdsOrMonthKeys(
        snapshotIds: List<String>,
        monthKeys: List<String>,
    ): List<PassbookNetWorthSnapshotEntity> {
        val distinctIds = snapshotIds.distinct()
        val distinctMonths = monthKeys.distinct()
        if (distinctIds.isEmpty() && distinctMonths.isEmpty()) return emptyList()
        val mergedById = LinkedHashMap<String, PassbookNetWorthSnapshotEntity>()
        for (chunk in distinctIds.chunked(NET_WORTH_LOOKUP_CHUNK_SIZE)) {
            for (row in getSnapshotsByIdsChunk(chunk)) {
                mergedById[row.snapshotId] = row
            }
        }
        for (chunk in distinctMonths.chunked(NET_WORTH_LOOKUP_CHUNK_SIZE)) {
            for (row in getSnapshotsByMonthKeysChunk(chunk)) {
                mergedById[row.snapshotId] = row
            }
        }
        return mergedById.values.toList()
    }
}

private const val NET_WORTH_LOOKUP_CHUNK_SIZE = 200
