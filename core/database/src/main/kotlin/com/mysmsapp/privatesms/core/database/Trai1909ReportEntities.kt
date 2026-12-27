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
 * Lifecycle status of a locally logged TRAI 1909 spam complaint SMS.
 */
enum class Trai1909ReportStatus {
    QUEUED,
    FAILED,
    ACKNOWLEDGED,
    ;

    companion object {
        fun fromStorageValue(raw: String?): Trai1909ReportStatus =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: QUEUED
    }
}

/**
 * Persistent local ledger entry for an outbound TRAI DND 1909 spam complaint attempt.
 *
 * Stored exclusively in the encrypted local Room database (`trai_1909_reports`). Deleting or
 * updating rows in this table never modifies or deletes provider-backed SMS rows.
 */
@Entity(
    tableName = "trai_1909_reports",
    indices = [
        Index(value = ["created_at_epoch_millis"]),
        Index(value = ["normalized_sender", "created_at_epoch_millis"]),
        Index(value = ["status", "created_at_epoch_millis"]),
    ],
)
data class Trai1909ReportEntity(
    @PrimaryKey
    @ColumnInfo(name = "report_id")
    val reportId: String,
    @ColumnInfo(name = "sender_address")
    val senderAddress: String,
    @ColumnInfo(name = "normalized_sender")
    val normalizedSender: String,
    @ColumnInfo(name = "complaint_excerpt")
    val complaintExcerpt: String,
    @ColumnInfo(name = "dispatched_payload")
    val dispatchedPayload: String,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "failure_reason")
    val failureReason: String? = null,
    @ColumnInfo(name = "carrier_reference_id")
    val carrierReferenceId: String? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "acknowledged_at_epoch_millis")
    val acknowledgedAtEpochMillis: Long? = null,
)

@Dao
@Suppress("TooManyFunctions")
interface Trai1909ReportDao {
    @Query("SELECT * FROM trai_1909_reports ORDER BY created_at_epoch_millis DESC, report_id DESC")
    fun observeAll(): Flow<List<Trai1909ReportEntity>>

    @Query("SELECT * FROM trai_1909_reports ORDER BY created_at_epoch_millis DESC, report_id DESC")
    suspend fun getAll(): List<Trai1909ReportEntity>

    @Query("SELECT * FROM trai_1909_reports WHERE report_id = :reportId LIMIT 1")
    suspend fun getById(reportId: String): Trai1909ReportEntity?

    suspend fun getByIds(reportIds: List<String>): List<Trai1909ReportEntity> {
        if (reportIds.isEmpty()) return emptyList()
        val targets = reportIds.toSet()
        return getAll().filter { it.reportId in targets }
    }

    @Query(
        "SELECT * FROM trai_1909_reports " +
            "WHERE status = 'QUEUED' AND created_at_epoch_millis >= :sinceEpochMillis " +
            "ORDER BY created_at_epoch_millis DESC, report_id DESC LIMIT :limit",
    )
    suspend fun getRecentQueued(
        sinceEpochMillis: Long,
        limit: Int = DEFAULT_RECENT_QUEUED_LIMIT,
    ): List<Trai1909ReportEntity>

    @Upsert
    suspend fun upsert(entity: Trai1909ReportEntity)

    @Upsert
    suspend fun upsertAll(entities: List<Trai1909ReportEntity>)

    @Query(
        "UPDATE trai_1909_reports " +
            "SET status = 'ACKNOWLEDGED', " +
            "carrier_reference_id = :carrierReferenceId, " +
            "failure_reason = NULL, " +
            "updated_at_epoch_millis = :acknowledgedAtEpochMillis, " +
            "acknowledged_at_epoch_millis = :acknowledgedAtEpochMillis " +
            "WHERE report_id = :reportId AND status = 'QUEUED'",
    )
    suspend fun markAcknowledged(
        reportId: String,
        carrierReferenceId: String?,
        acknowledgedAtEpochMillis: Long,
    ): Int

    @Query(
        "UPDATE trai_1909_reports " +
            "SET status = 'FAILED', " +
            "failure_reason = :failureReason, " +
            "updated_at_epoch_millis = :updatedAtEpochMillis " +
            "WHERE report_id = :reportId AND status = 'QUEUED'",
    )
    suspend fun markFailed(
        reportId: String,
        failureReason: String,
        updatedAtEpochMillis: Long,
    ): Int

    @Query("DELETE FROM trai_1909_reports WHERE report_id = :reportId")
    suspend fun deleteById(reportId: String): Int

    @Query("DELETE FROM trai_1909_reports")
    suspend fun deleteAll(): Int

    companion object {
        const val DEFAULT_RECENT_QUEUED_LIMIT = 50
        internal const val RESTORE_LOOKUP_CHUNK_SIZE = 200
    }
}

@Dao
@Suppress("TooManyFunctions")
internal interface RoomTrai1909ReportDao : Trai1909ReportDao {
    @Query("SELECT * FROM trai_1909_reports WHERE report_id IN (:reportIds)")
    suspend fun getByIdsChunk(reportIds: List<String>): List<Trai1909ReportEntity>

    override suspend fun getByIds(reportIds: List<String>): List<Trai1909ReportEntity> {
        val distinctIds = reportIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= Trai1909ReportDao.RESTORE_LOOKUP_CHUNK_SIZE) {
            return getByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(Trai1909ReportDao.RESTORE_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            getByIdsChunk(chunk)
        }
    }
}
