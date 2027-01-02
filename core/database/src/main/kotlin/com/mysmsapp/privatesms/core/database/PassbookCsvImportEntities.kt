package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.flow.Flow

/**
 * Encrypted Room entity recording metadata for each offline CSV statement import batch
 * (`imported_statement_batches`).
 *
 * Kept strictly isolated from `sms_message_meta` and `financial_transactions` so Golden Message
 * Safety is never violated and batch undo deletes only imported transactions.
 */
@Entity(
    tableName = "imported_statement_batches",
    indices = [
        Index(value = ["imported_at_epoch_millis", "batch_id"]),
    ],
)
data class ImportedStatementBatchEntity(
    @PrimaryKey
    @ColumnInfo(name = "batch_id")
    val batchId: String,
    @ColumnInfo(name = "file_name")
    val fileName: String,
    @ColumnInfo(name = "source_preset")
    val sourcePreset: String,
    @ColumnInfo(name = "total_rows")
    val totalRows: Int,
    @ColumnInfo(name = "imported_count")
    val importedCount: Int,
    @ColumnInfo(name = "duplicate_skipped_count")
    val duplicateSkippedCount: Int,
    @ColumnInfo(name = "error_count")
    val errorCount: Int,
    @ColumnInfo(name = "imported_at_epoch_millis")
    val importedAtEpochMillis: Long,
)

/**
 * Encrypted Room entity persisting offline CSV-imported transactions inside SQLCipher
 * (`imported_financial_transactions`).
 *
 * Linked exclusively to [ImportedStatementBatchEntity] via `ON DELETE CASCADE` so undoing a batch
 * removes every imported row cleanly without touching SMS-derived `financial_transactions` or
 * `sms_message_meta`.
 */
@Entity(
    tableName = "imported_financial_transactions",
    foreignKeys = [
        ForeignKey(
            entity = ImportedStatementBatchEntity::class,
            parentColumns = ["batch_id"],
            childColumns = ["batch_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["batch_id", "row_number"]),
        Index(value = ["occurred_at_epoch_millis", "id"]),
        Index(value = ["account_id", "occurred_at_epoch_millis"]),
        Index(value = ["last4", "merchant_normalized", "amount_paise", "occurred_at_epoch_millis"]),
        Index(value = ["rrn"]),
    ],
)
data class ImportedFinancialTransactionEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "batch_id")
    val batchId: String,
    @ColumnInfo(name = "row_number")
    val rowNumber: Int,
    @ColumnInfo(name = "account_id")
    val accountId: String,
    @ColumnInfo(name = "institution")
    val institution: String,
    @ColumnInfo(name = "account_kind")
    val accountKind: AccountKind,
    @ColumnInfo(name = "last4")
    val last4: String,
    @ColumnInfo(name = "state")
    val state: FinancialTransactionState,
    @ColumnInfo(name = "rrn")
    val rrn: String? = null,
    @ColumnInfo(name = "merchant_raw")
    val merchantRaw: String,
    @ColumnInfo(name = "merchant_normalized")
    val merchantNormalized: String,
    @ColumnInfo(name = "merchant_display_name")
    val merchantDisplayName: String,
    @ColumnInfo(name = "amount_paise")
    val amountPaise: Long,
    @ColumnInfo(name = "occurred_at_epoch_millis")
    val occurredAtEpochMillis: Long,
    @ColumnInfo(name = "payment_rail")
    val paymentRail: PaymentRail,
    @ColumnInfo(name = "direction")
    val direction: TransactionDirection,
    @ColumnInfo(name = "currency_code", defaultValue = "'INR'")
    val currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE,
    @ColumnInfo(name = "category_name")
    val categoryName: String? = null,
    @ColumnInfo(name = "tags_serialized")
    val tagsSerialized: String? = null,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
) {
    init {
        AccountMaskValidator.requireMaskedLast4(last4)
    }

    fun toDomain(): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = id,
            accountId = accountId,
            institution = institution,
            accountKind = accountKind,
            last4 = last4,
            state = state,
            mandateStatus = MandateLifecycleStatus.NONE,
            rrn = rrn,
            merchantRaw = merchantRaw,
            merchantNormalized = merchantNormalized,
            merchantDisplayName = merchantDisplayName,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = paymentRail,
            direction = direction,
            confidence = 1.0f,
            userOverridden = false,
            currencyCode = currencyCode,
        )
}

@Suppress("TooManyFunctions")
@Dao
interface PassbookCsvImportDao {
    @Query(
        "SELECT * FROM imported_statement_batches " +
            "ORDER BY imported_at_epoch_millis DESC, batch_id DESC LIMIT :limit",
    )
    fun observeRecentBatches(limit: Int = DEFAULT_RECENT_BATCH_LIMIT): Flow<List<ImportedStatementBatchEntity>>

    @Query(
        "SELECT * FROM imported_statement_batches " +
            "ORDER BY imported_at_epoch_millis DESC, batch_id DESC LIMIT :limit",
    )
    suspend fun getRecentBatchesSnapshot(limit: Int = DEFAULT_RECENT_BATCH_LIMIT): List<ImportedStatementBatchEntity>

    @Query(
        "SELECT * FROM imported_statement_batches " +
            "ORDER BY imported_at_epoch_millis DESC, batch_id DESC",
    )
    suspend fun getAllBatchesSnapshot(): List<ImportedStatementBatchEntity>

    @Query(
        """
        SELECT * FROM imported_statement_batches
        WHERE imported_at_epoch_millis < :afterImportedAtEpochMillis
           OR (imported_at_epoch_millis = :afterImportedAtEpochMillis AND batch_id < :afterBatchId)
        ORDER BY imported_at_epoch_millis DESC, batch_id DESC
        LIMIT :limit
        """,
    )
    suspend fun getBatchesPageAfter(
        afterImportedAtEpochMillis: Long,
        afterBatchId: String,
        limit: Int,
    ): List<ImportedStatementBatchEntity>

    suspend fun getBatchesByIds(batchIds: List<String>): List<ImportedStatementBatchEntity> {
        if (batchIds.isEmpty()) return emptyList()
        val targets = batchIds.toSet()
        return getAllBatchesSnapshot().filter { it.batchId in targets }
    }

    suspend fun getExistingBatchIds(batchIds: List<String>): List<String> = getBatchesByIds(batchIds).map { it.batchId }

    @Upsert
    suspend fun upsertBatches(batches: List<ImportedStatementBatchEntity>)

    @Upsert
    suspend fun upsertTransactions(transactions: List<ImportedFinancialTransactionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBatch(batch: ImportedStatementBatchEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransactions(transactions: List<ImportedFinancialTransactionEntity>)

    @Transaction
    suspend fun commitBatch(
        batch: ImportedStatementBatchEntity,
        transactions: List<ImportedFinancialTransactionEntity>,
    ) {
        insertBatch(batch)
        transactions.chunked(INSERT_CHUNK_SIZE).forEach { chunk ->
            insertTransactions(chunk)
        }
    }

    @Query("DELETE FROM imported_financial_transactions WHERE batch_id = :batchId")
    suspend fun deleteTransactionsByBatchId(batchId: String): Int

    @Query("DELETE FROM imported_statement_batches WHERE batch_id = :batchId")
    suspend fun deleteBatchById(batchId: String): Int

    @Transaction
    suspend fun undoBatch(batchId: String): Int {
        val deletedRows = deleteTransactionsByBatchId(batchId)
        deleteBatchById(batchId)
        return deletedRows
    }

    @Query(
        "SELECT * FROM imported_financial_transactions " +
            "WHERE occurred_at_epoch_millis >= :startInclusiveMillis " +
            "AND occurred_at_epoch_millis < :endExclusiveMillis " +
            "ORDER BY occurred_at_epoch_millis DESC, id DESC",
    )
    fun observeTransactionsInWindow(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): Flow<List<ImportedFinancialTransactionEntity>>

    @Query("SELECT * FROM imported_financial_transactions ORDER BY occurred_at_epoch_millis DESC, id DESC")
    fun observeAllTransactions(): Flow<List<ImportedFinancialTransactionEntity>>

    @Query("SELECT * FROM imported_financial_transactions ORDER BY occurred_at_epoch_millis DESC, id DESC")
    suspend fun getAllTransactionsSnapshot(): List<ImportedFinancialTransactionEntity>

    @Query(
        """
        SELECT * FROM imported_financial_transactions
        ORDER BY occurred_at_epoch_millis DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun getTransactionsFirstPage(limit: Int): List<ImportedFinancialTransactionEntity>

    @Query(
        """
        SELECT * FROM imported_financial_transactions
        WHERE occurred_at_epoch_millis < :afterOccurredAtEpochMillis
           OR (occurred_at_epoch_millis = :afterOccurredAtEpochMillis AND id < :afterId)
        ORDER BY occurred_at_epoch_millis DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun getTransactionsPageAfter(
        afterOccurredAtEpochMillis: Long,
        afterId: String,
        limit: Int,
    ): List<ImportedFinancialTransactionEntity>

    @Query(
        "SELECT * FROM imported_financial_transactions " +
            "WHERE occurred_at_epoch_millis >= :startInclusiveMillis " +
            "AND occurred_at_epoch_millis < :endExclusiveMillis " +
            "ORDER BY occurred_at_epoch_millis DESC, id DESC",
    )
    suspend fun getTransactionsInWindowSnapshot(
        startInclusiveMillis: Long,
        endExclusiveMillis: Long,
    ): List<ImportedFinancialTransactionEntity>

    suspend fun getTransactionsByRrns(rrns: List<String>): List<ImportedFinancialTransactionEntity> {
        val targets = rrns.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toSet()
        if (targets.isEmpty()) return emptyList()
        return getAllTransactionsSnapshot().filter { it.rrn?.trim() in targets }
    }

    @Query(
        "SELECT * FROM imported_financial_transactions " +
            "WHERE account_id = :accountId " +
            "ORDER BY occurred_at_epoch_millis DESC, id DESC",
    )
    suspend fun getTransactionsByAccountId(accountId: String): List<ImportedFinancialTransactionEntity>

    suspend fun getTransactionsByIds(transactionIds: List<String>): List<ImportedFinancialTransactionEntity> {
        if (transactionIds.isEmpty()) return emptyList()
        val targets = transactionIds.toSet()
        return getAllTransactionsSnapshot().filter { it.id in targets }
    }

    suspend fun getExistingTransactionIds(transactionIds: List<String>): List<String> = getTransactionsByIds(transactionIds).map { it.id }

    @Query("SELECT * FROM imported_financial_transactions WHERE batch_id = :batchId ORDER BY row_number ASC")
    suspend fun getTransactionsByBatchId(batchId: String): List<ImportedFinancialTransactionEntity>

    @Query(
        "SELECT MIN(occurred_at_epoch_millis) AS minTimestampMillis, " +
            "MAX(occurred_at_epoch_millis) AS maxTimestampMillis " +
            "FROM imported_financial_transactions",
    )
    fun observeTransactionTimeBounds(): Flow<TransactionTimeBoundsProjection>

    @Query(
        """
        WITH RECURSIVE distinct_months(ts) AS (
            SELECT MIN(occurred_at_epoch_millis)
            FROM imported_financial_transactions
            WHERE occurred_at_epoch_millis IS NOT NULL
            UNION ALL
            SELECT (
                SELECT MIN(t.occurred_at_epoch_millis)
                FROM imported_financial_transactions t
                WHERE t.occurred_at_epoch_millis >= (
                    CAST(
                        strftime(
                            '%s',
                            strftime('%Y-%m-01 00:00:00', (distinct_months.ts + 19800000) / 1000, 'unixepoch'),
                            '+1 month'
                        ) AS INTEGER
                    ) * 1000 - 19800000
                )
            )
            FROM distinct_months
            WHERE distinct_months.ts IS NOT NULL
        )
        SELECT strftime('%Y-%m', (ts + 19800000) / 1000, 'unixepoch')
        FROM distinct_months
        WHERE ts IS NOT NULL
        """,
    )
    fun observeDistinctTransactionYearMonths(): Flow<List<String>>

    companion object {
        const val DEFAULT_RECENT_BATCH_LIMIT: Int = 50
        private const val INSERT_CHUNK_SIZE: Int = 250
    }
}

@Dao
@Suppress("TooManyFunctions")
internal interface RoomPassbookCsvImportDao : PassbookCsvImportDao {
    @Query("SELECT * FROM imported_statement_batches WHERE batch_id IN (:batchIds)")
    suspend fun getBatchesByIdsChunk(batchIds: List<String>): List<ImportedStatementBatchEntity>

    override suspend fun getBatchesByIds(batchIds: List<String>): List<ImportedStatementBatchEntity> {
        val distinctIds = batchIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= CSV_IMPORT_LOOKUP_CHUNK_SIZE) {
            return getBatchesByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(CSV_IMPORT_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getBatchesByIdsChunk(chunk)
        }
    }

    @Query("SELECT batch_id FROM imported_statement_batches WHERE batch_id IN (:batchIds)")
    suspend fun getExistingBatchIdsChunk(batchIds: List<String>): List<String>

    override suspend fun getExistingBatchIds(batchIds: List<String>): List<String> {
        val distinctIds = batchIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= CSV_IMPORT_LOOKUP_CHUNK_SIZE) {
            return getExistingBatchIdsChunk(distinctIds)
        }
        return distinctIds.chunked(CSV_IMPORT_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getExistingBatchIdsChunk(chunk)
        }
    }

    @Query("SELECT * FROM imported_financial_transactions WHERE id IN (:transactionIds)")
    suspend fun getTransactionsByIdsChunk(transactionIds: List<String>): List<ImportedFinancialTransactionEntity>

    override suspend fun getTransactionsByIds(transactionIds: List<String>): List<ImportedFinancialTransactionEntity> {
        val distinctIds = transactionIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= CSV_IMPORT_LOOKUP_CHUNK_SIZE) {
            return getTransactionsByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(CSV_IMPORT_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getTransactionsByIdsChunk(chunk)
        }
    }

    @Query("SELECT id FROM imported_financial_transactions WHERE id IN (:transactionIds)")
    suspend fun getExistingTransactionIdsChunk(transactionIds: List<String>): List<String>

    override suspend fun getExistingTransactionIds(transactionIds: List<String>): List<String> {
        val distinctIds = transactionIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= CSV_IMPORT_LOOKUP_CHUNK_SIZE) {
            return getExistingTransactionIdsChunk(distinctIds)
        }
        return distinctIds.chunked(CSV_IMPORT_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getExistingTransactionIdsChunk(chunk)
        }
    }

    @Query(
        "SELECT * FROM imported_financial_transactions " +
            "WHERE rrn IN (:rrns) " +
            "ORDER BY occurred_at_epoch_millis DESC, id DESC",
    )
    suspend fun getTransactionsByRrnsChunk(rrns: List<String>): List<ImportedFinancialTransactionEntity>

    override suspend fun getTransactionsByRrns(rrns: List<String>): List<ImportedFinancialTransactionEntity> {
        val distinctRrns = rrns.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct()
        if (distinctRrns.isEmpty()) return emptyList()
        if (distinctRrns.size <= CSV_IMPORT_LOOKUP_CHUNK_SIZE) {
            return getTransactionsByRrnsChunk(distinctRrns)
        }
        return distinctRrns.chunked(CSV_IMPORT_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getTransactionsByRrnsChunk(chunk)
        }
    }
}

private const val CSV_IMPORT_LOOKUP_CHUNK_SIZE = 200
