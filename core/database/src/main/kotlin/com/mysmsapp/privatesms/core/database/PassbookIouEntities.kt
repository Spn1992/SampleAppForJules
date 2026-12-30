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
 * Encrypted Room entity persisting Passbook IOU (lent / borrowed) entries inside SQLCipher
 * (`passbook_iou_entries`).
 *
 * Cleared automatically during full app data erasure (`database.clearAllTables()`).
 */
@Entity(
    tableName = "passbook_iou_entries",
    indices = [
        Index(value = ["normalized_counterparty_key", "updated_at_epoch_millis"]),
        Index(value = ["settlement_status", "updated_at_epoch_millis"]),
        Index(value = ["source_transaction_id"]),
        Index(value = ["split_group_id"]),
    ],
)
data class PassbookIouEntryEntity(
    @PrimaryKey
    @ColumnInfo(name = "iou_id")
    val iouId: String,
    @ColumnInfo(name = "counterparty_name")
    val counterpartyName: String,
    @ColumnInfo(name = "normalized_counterparty_key")
    val normalizedCounterpartyKey: String,
    @ColumnInfo(name = "direction")
    val direction: String,
    @ColumnInfo(name = "principal_amount_paise")
    val principalAmountPaise: Long,
    @ColumnInfo(name = "currency_code", defaultValue = "'INR'")
    val currencyCode: String = "INR",
    @ColumnInfo(name = "source_transaction_id")
    val sourceTransactionId: String? = null,
    @ColumnInfo(name = "due_date_epoch_millis")
    val dueDateEpochMillis: Long? = null,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "settlement_status", defaultValue = "'OPEN'")
    val settlementStatus: String = "OPEN",
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "split_group_id")
    val splitGroupId: String? = null,
    @ColumnInfo(name = "split_mode")
    val splitMode: String? = null,
)

/**
 * Encrypted Room entity persisting partial or full settlement links (either linked to a
 * Passbook repayment transaction or recorded as a manual cash settlement) against a
 * [PassbookIouEntryEntity] inside SQLCipher (`passbook_iou_settlement_links`).
 *
 * Cascades automatically when the parent IOU entry is deleted (`ON DELETE CASCADE`).
 */
@Entity(
    tableName = "passbook_iou_settlement_links",
    foreignKeys = [
        ForeignKey(
            entity = PassbookIouEntryEntity::class,
            parentColumns = ["iou_id"],
            childColumns = ["iou_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["iou_id", "settled_at_epoch_millis"]),
        Index(value = ["repayment_transaction_id"]),
        Index(value = ["updated_at_epoch_millis"]),
    ],
)
data class PassbookIouSettlementLinkEntity(
    @PrimaryKey
    @ColumnInfo(name = "settlement_id")
    val settlementId: String,
    @ColumnInfo(name = "iou_id")
    val iouId: String,
    @ColumnInfo(name = "repayment_transaction_id")
    val repaymentTransactionId: String? = null,
    @ColumnInfo(name = "amount_paise")
    val amountPaise: Long,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "settled_at_epoch_millis")
    val settledAtEpochMillis: Long,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Dao
@Suppress("TooManyFunctions")
interface PassbookIouDao {
    @Query("SELECT * FROM passbook_iou_entries ORDER BY settlement_status ASC, updated_at_epoch_millis DESC, iou_id ASC")
    fun observeAllEntries(): Flow<List<PassbookIouEntryEntity>>

    @Query("SELECT * FROM passbook_iou_entries ORDER BY settlement_status ASC, updated_at_epoch_millis DESC, iou_id ASC")
    suspend fun getAllEntriesSnapshot(): List<PassbookIouEntryEntity>

    suspend fun getEntriesByIds(iouIds: List<String>): List<PassbookIouEntryEntity> {
        if (iouIds.isEmpty()) return emptyList()
        val targets = iouIds.toSet()
        return getAllEntriesSnapshot().filter { it.iouId in targets }
    }

    suspend fun getExistingEntryIds(iouIds: List<String>): List<String> = getEntriesByIds(iouIds).map { it.iouId }

    @Upsert
    suspend fun upsertEntry(entity: PassbookIouEntryEntity)

    @Upsert
    suspend fun upsertEntries(entities: List<PassbookIouEntryEntity>)

    @Query("DELETE FROM passbook_iou_entries WHERE iou_id = :iouId")
    suspend fun deleteEntryById(iouId: String)

    @Transaction
    suspend fun applySplitBatch(
        entriesToUpsert: List<PassbookIouEntryEntity>,
        entryIdsToDelete: List<String>,
    ) {
        entryIdsToDelete.forEach { iouId ->
            deleteEntryById(iouId)
        }
        if (entriesToUpsert.isNotEmpty()) {
            upsertEntries(entriesToUpsert)
        }
    }

    @Transaction
    suspend fun applySettlementBatch(
        entriesToUpsert: List<PassbookIouEntryEntity>,
        settlementLinksToUpsert: List<PassbookIouSettlementLinkEntity>,
    ) {
        if (entriesToUpsert.isNotEmpty()) {
            upsertEntries(entriesToUpsert)
        }
        if (settlementLinksToUpsert.isNotEmpty()) {
            upsertSettlementLinks(settlementLinksToUpsert)
        }
    }

    @Query(
        "SELECT * FROM passbook_iou_settlement_links " +
            "ORDER BY settled_at_epoch_millis DESC, updated_at_epoch_millis DESC, settlement_id ASC",
    )
    fun observeAllSettlementLinks(): Flow<List<PassbookIouSettlementLinkEntity>>

    @Query(
        "SELECT * FROM passbook_iou_settlement_links " +
            "ORDER BY settled_at_epoch_millis DESC, updated_at_epoch_millis DESC, settlement_id ASC",
    )
    suspend fun getAllSettlementLinksSnapshot(): List<PassbookIouSettlementLinkEntity>

    @Upsert
    suspend fun upsertSettlementLink(entity: PassbookIouSettlementLinkEntity)

    @Upsert
    suspend fun upsertSettlementLinks(entities: List<PassbookIouSettlementLinkEntity>)

    @Query("DELETE FROM passbook_iou_settlement_links WHERE settlement_id = :settlementId")
    suspend fun deleteSettlementLinkById(settlementId: String)

    suspend fun getSettlementLinksByIds(settlementIds: List<String>): List<PassbookIouSettlementLinkEntity> {
        if (settlementIds.isEmpty()) return emptyList()
        val targets = settlementIds.toSet()
        return getAllSettlementLinksSnapshot().filter { it.settlementId in targets }
    }
}

@Dao
@Suppress("TooManyFunctions")
internal interface RoomPassbookIouDao : PassbookIouDao {
    @Query("SELECT * FROM passbook_iou_entries WHERE iou_id IN (:iouIds)")
    suspend fun getEntriesByIdsChunk(iouIds: List<String>): List<PassbookIouEntryEntity>

    override suspend fun getEntriesByIds(iouIds: List<String>): List<PassbookIouEntryEntity> {
        val distinctIds = iouIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= IOU_LOOKUP_CHUNK_SIZE) {
            return getEntriesByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(IOU_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getEntriesByIdsChunk(chunk)
        }
    }

    @Query("SELECT iou_id FROM passbook_iou_entries WHERE iou_id IN (:iouIds)")
    suspend fun getExistingEntryIdsChunk(iouIds: List<String>): List<String>

    override suspend fun getExistingEntryIds(iouIds: List<String>): List<String> {
        val distinctIds = iouIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= IOU_LOOKUP_CHUNK_SIZE) {
            return getExistingEntryIdsChunk(distinctIds)
        }
        return distinctIds.chunked(IOU_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getExistingEntryIdsChunk(chunk)
        }
    }

    @Query("SELECT * FROM passbook_iou_settlement_links WHERE settlement_id IN (:settlementIds)")
    suspend fun getSettlementLinksByIdsChunk(settlementIds: List<String>): List<PassbookIouSettlementLinkEntity>

    override suspend fun getSettlementLinksByIds(settlementIds: List<String>): List<PassbookIouSettlementLinkEntity> {
        val distinctIds = settlementIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= IOU_LOOKUP_CHUNK_SIZE) {
            return getSettlementLinksByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(IOU_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getSettlementLinksByIdsChunk(chunk)
        }
    }
}

private const val IOU_LOOKUP_CHUNK_SIZE = 200
