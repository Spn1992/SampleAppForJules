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
 * Encrypted Room entity indexing offline Passbook receipt attachments (`passbook_receipt_attachments`).
 *
 * Each row references an AES-256-GCM encrypted file stored exclusively in app-private
 * `filesDir/passbook_receipts/`. Works uniformly for SMS-derived, manual cash, and CSV-imported
 * transactions via [transactionId].
 *
 * Cleared automatically during full app data erasure (`database.clearAllTables()`), paired with
 * deleting all files inside `filesDir/passbook_receipts/`.
 */
@Entity(
    tableName = "passbook_receipt_attachments",
    indices = [
        Index(value = ["transaction_id", "created_at_epoch_millis", "attachment_id"]),
        Index(value = ["created_at_epoch_millis", "attachment_id"]),
        Index(value = ["sha256_hex"]),
    ],
)
data class PassbookReceiptAttachmentEntity(
    @PrimaryKey
    @ColumnInfo(name = "attachment_id")
    val attachmentId: String,
    @ColumnInfo(name = "transaction_id")
    val transactionId: String,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "mime_type")
    val mimeType: String,
    @ColumnInfo(name = "relative_file_path")
    val relativeFilePath: String,
    @ColumnInfo(name = "plaintext_byte_size")
    val plaintextByteSize: Long,
    @ColumnInfo(name = "encrypted_byte_size")
    val encryptedByteSize: Long,
    @ColumnInfo(name = "sha256_hex")
    val sha256Hex: String,
    @ColumnInfo(name = "image_width")
    val imageWidth: Int? = null,
    @ColumnInfo(name = "image_height")
    val imageHeight: Int? = null,
    @ColumnInfo(name = "page_count")
    val pageCount: Int? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Suppress("TooManyFunctions")
interface PassbookReceiptAttachmentDao {
    fun observeAll(): Flow<List<PassbookReceiptAttachmentEntity>>

    fun observeByTransactionId(transactionId: String): Flow<List<PassbookReceiptAttachmentEntity>>

    suspend fun getByTransactionIdSnapshot(transactionId: String): List<PassbookReceiptAttachmentEntity>

    suspend fun getByTransactionIds(transactionIds: List<String>): List<PassbookReceiptAttachmentEntity>

    suspend fun getById(attachmentId: String): PassbookReceiptAttachmentEntity?

    suspend fun getByIds(attachmentIds: List<String>): List<PassbookReceiptAttachmentEntity>

    suspend fun getAllSnapshot(): List<PassbookReceiptAttachmentEntity>

    suspend fun getFirstPage(limit: Int): List<PassbookReceiptAttachmentEntity>

    suspend fun getPageAfter(
        afterCreatedAtEpochMillis: Long,
        afterAttachmentId: String,
        limit: Int,
    ): List<PassbookReceiptAttachmentEntity>

    suspend fun countByTransactionId(transactionId: String): Int

    suspend fun totalPlaintextBytesByTransactionId(transactionId: String): Long

    suspend fun upsert(entity: PassbookReceiptAttachmentEntity)

    suspend fun upsertAll(entities: List<PassbookReceiptAttachmentEntity>)

    suspend fun deleteById(attachmentId: String): Int

    suspend fun deleteByTransactionId(transactionId: String): Int

    suspend fun deleteByTransactionIds(transactionIds: List<String>): Int

    suspend fun deleteAll()
}

@Suppress("TooManyFunctions")
@Dao
internal interface RoomPassbookReceiptAttachmentDao : PassbookReceiptAttachmentDao {
    @Query(
        """
        SELECT * FROM passbook_receipt_attachments
        ORDER BY created_at_epoch_millis ASC, attachment_id ASC
        """,
    )
    override fun observeAll(): Flow<List<PassbookReceiptAttachmentEntity>>

    @Query(
        """
        SELECT * FROM passbook_receipt_attachments
        WHERE transaction_id = :transactionId
        ORDER BY created_at_epoch_millis ASC, attachment_id ASC
        """,
    )
    override fun observeByTransactionId(transactionId: String): Flow<List<PassbookReceiptAttachmentEntity>>

    @Query(
        """
        SELECT * FROM passbook_receipt_attachments
        WHERE transaction_id = :transactionId
        ORDER BY created_at_epoch_millis ASC, attachment_id ASC
        """,
    )
    override suspend fun getByTransactionIdSnapshot(transactionId: String): List<PassbookReceiptAttachmentEntity>

    @Query(
        """
        SELECT * FROM passbook_receipt_attachments
        WHERE transaction_id IN (:transactionIds)
        ORDER BY created_at_epoch_millis ASC, attachment_id ASC
        """,
    )
    override suspend fun getByTransactionIds(transactionIds: List<String>): List<PassbookReceiptAttachmentEntity>

    @Query(
        """
        SELECT * FROM passbook_receipt_attachments
        WHERE attachment_id = :attachmentId
        LIMIT 1
        """,
    )
    override suspend fun getById(attachmentId: String): PassbookReceiptAttachmentEntity?

    @Query(
        """
        SELECT * FROM passbook_receipt_attachments
        WHERE attachment_id IN (:attachmentIds)
        """,
    )
    override suspend fun getByIds(attachmentIds: List<String>): List<PassbookReceiptAttachmentEntity>

    @Query(
        """
        SELECT * FROM passbook_receipt_attachments
        ORDER BY created_at_epoch_millis ASC, attachment_id ASC
        """,
    )
    override suspend fun getAllSnapshot(): List<PassbookReceiptAttachmentEntity>

    @Query(
        """
        SELECT * FROM passbook_receipt_attachments
        ORDER BY created_at_epoch_millis ASC, attachment_id ASC
        LIMIT :limit
        """,
    )
    override suspend fun getFirstPage(limit: Int): List<PassbookReceiptAttachmentEntity>

    @Query(
        """
        SELECT * FROM passbook_receipt_attachments
        WHERE created_at_epoch_millis > :afterCreatedAtEpochMillis
           OR (created_at_epoch_millis = :afterCreatedAtEpochMillis AND attachment_id > :afterAttachmentId)
        ORDER BY created_at_epoch_millis ASC, attachment_id ASC
        LIMIT :limit
        """,
    )
    override suspend fun getPageAfter(
        afterCreatedAtEpochMillis: Long,
        afterAttachmentId: String,
        limit: Int,
    ): List<PassbookReceiptAttachmentEntity>

    @Query(
        """
        SELECT COUNT(*) FROM passbook_receipt_attachments
        WHERE transaction_id = :transactionId
        """,
    )
    override suspend fun countByTransactionId(transactionId: String): Int

    @Query(
        """
        SELECT COALESCE(SUM(plaintext_byte_size), 0) FROM passbook_receipt_attachments
        WHERE transaction_id = :transactionId
        """,
    )
    override suspend fun totalPlaintextBytesByTransactionId(transactionId: String): Long

    @Upsert
    override suspend fun upsert(entity: PassbookReceiptAttachmentEntity)

    @Upsert
    override suspend fun upsertAll(entities: List<PassbookReceiptAttachmentEntity>)

    @Query(
        """
        DELETE FROM passbook_receipt_attachments
        WHERE attachment_id = :attachmentId
        """,
    )
    override suspend fun deleteById(attachmentId: String): Int

    @Query(
        """
        DELETE FROM passbook_receipt_attachments
        WHERE transaction_id = :transactionId
        """,
    )
    override suspend fun deleteByTransactionId(transactionId: String): Int

    @Query(
        """
        DELETE FROM passbook_receipt_attachments
        WHERE transaction_id IN (:transactionIds)
        """,
    )
    override suspend fun deleteByTransactionIds(transactionIds: List<String>): Int

    @Query("DELETE FROM passbook_receipt_attachments")
    override suspend fun deleteAll()
}
