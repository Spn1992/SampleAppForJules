package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

object JournalTransport {
    const val SMS = "SMS"
    const val MMS_WAP_PUSH = "MMS_WAP_PUSH"
}

object JournalEntryStatus {
    const val PENDING = "PENDING"
    const val COMMITTED = "COMMITTED"
    const val FAILED = "FAILED"
}

object OutboundDeliveryState {
    const val QUEUED = "QUEUED"
    const val SENDING = "SENDING"
    const val SENT = "SENT"
    const val DELIVERED = "DELIVERED"
    const val FAILED = "FAILED"
    const val NEEDS_ATTENTION = "NEEDS_ATTENTION"
}

object MmsDownloadState {
    const val NONE = "NONE"
    const val PENDING = "PENDING"
    const val DOWNLOADING = "DOWNLOADING"
    const val FAILED = "FAILED"
    const val COMPLETED = "COMPLETED"
}

/**
 * Encrypted write-ahead carrier PDU journal (`inbound_pdu_journal`).
 *
 * Raw carrier PDU bytes are stored in [rawPduBlob] inside `goAsync()` before acknowledging
 * `SMS_DELIVER` or `WAP_PUSH_DELIVER`, and are purged (`SET raw_pdu_blob = NULL`) immediately
 * after `TelephonyProvider` commits the message row.
 */
@Entity(
    tableName = "inbound_pdu_journal",
    indices = [
        Index(value = ["status", "created_at_epoch_millis"]),
    ],
)
data class InboundPduJournalEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "journal_id")
    val journalId: Long = 0L,
    @ColumnInfo(name = "transport")
    val transport: String,
    @ColumnInfo(name = "subscription_id")
    val subscriptionId: Int,
    @ColumnInfo(name = "pdu_format")
    val pduFormat: String?,
    @ColumnInfo(name = "raw_pdu_blob", typeAffinity = ColumnInfo.BLOB)
    val rawPduBlob: ByteArray?,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "provider_uri")
    val providerUri: String?,
    @ColumnInfo(name = "attempt_count")
    val attemptCount: Int,
    @ColumnInfo(name = "last_error_type")
    val lastErrorType: String?,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InboundPduJournalEntity) return false
        return journalId == other.journalId &&
            transport == other.transport &&
            subscriptionId == other.subscriptionId &&
            pduFormat == other.pduFormat &&
            rawPduBlob.contentEquals(other.rawPduBlob) &&
            status == other.status &&
            providerUri == other.providerUri &&
            attemptCount == other.attemptCount &&
            lastErrorType == other.lastErrorType &&
            createdAtEpochMillis == other.createdAtEpochMillis &&
            updatedAtEpochMillis == other.updatedAtEpochMillis
    }

    override fun hashCode(): Int {
        var result = journalId.hashCode()
        result = 31 * result + transport.hashCode()
        result = 31 * result + subscriptionId
        result = 31 * result + (pduFormat?.hashCode() ?: 0)
        result = 31 * result + (rawPduBlob?.contentHashCode() ?: 0)
        result = 31 * result + status.hashCode()
        result = 31 * result + (providerUri?.hashCode() ?: 0)
        result = 31 * result + attemptCount
        result = 31 * result + (lastErrorType?.hashCode() ?: 0)
        result = 31 * result + createdAtEpochMillis.hashCode()
        result = 31 * result + updatedAtEpochMillis.hashCode()
        return result
    }
}

/**
 * Durable outbound SMS queue (`outbound_queue`) for `ACTION_RESPOND_VIA_MESSAGE` quick-replies
 * and composer sends. Transitions to [OutboundDeliveryState.SENDING] on disk before invoking
 * `SmsManager` so crashes never send duplicate messages.
 */
@Entity(
    tableName = "outbound_queue",
    indices = [
        Index(value = ["delivery_state", "created_at_epoch_millis"]),
    ],
)
data class OutboundQueueEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "queue_id")
    val queueId: Long = 0L,
    @ColumnInfo(name = "destination_address")
    val destinationAddress: String,
    @ColumnInfo(name = "message_body")
    val messageBody: String,
    @ColumnInfo(name = "subscription_id")
    val subscriptionId: Int,
    @ColumnInfo(name = "source_action")
    val sourceAction: String,
    @ColumnInfo(name = "delivery_state")
    val deliveryState: String,
    @ColumnInfo(name = "provider_uri")
    val providerUri: String?,
    @ColumnInfo(name = "attempt_count")
    val attemptCount: Int,
    @ColumnInfo(name = "last_error_code")
    val lastErrorCode: Int?,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

/**
 * Synchronized Room conversation index (`thread_summaries`) reconciled from `Telephony.Sms`
 * and `Telephony.Mms` for instant multi-tab Smart Inbox rendering.
 */
@Entity(
    tableName = "thread_summaries",
    indices = [
        Index(value = ["last_message_epoch_millis"]),
        Index(value = ["category", "last_message_epoch_millis"]),
    ],
)
data class ThreadSummaryEntity(
    @PrimaryKey
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "sender_address")
    val senderAddress: String,
    @ColumnInfo(name = "display_title")
    val displayTitle: String,
    @ColumnInfo(name = "snippet")
    val snippet: String,
    @ColumnInfo(name = "last_message_epoch_millis")
    val lastMessageEpochMillis: Long,
    @ColumnInfo(name = "unread_count")
    val unreadCount: Int,
    @ColumnInfo(name = "message_count")
    val messageCount: Int,
    @ColumnInfo(name = "transport")
    val transport: String,
    @ColumnInfo(name = "subscription_id")
    val subscriptionId: Int,
    @ColumnInfo(name = "category")
    val category: String,
    @ColumnInfo(name = "trai_suffix")
    val traiSuffix: String?,
    @ColumnInfo(name = "labels_csv")
    val labelsCsv: String,
    @ColumnInfo(name = "is_otp")
    val isOtp: Boolean,
    @ColumnInfo(name = "is_starred")
    val isStarred: Boolean,
    @ColumnInfo(name = "mms_download_state")
    val mmsDownloadState: String,
    @ColumnInfo(name = "pending_mms_id")
    val pendingMmsId: Long?,
    @ColumnInfo(name = "pending_mms_content_location")
    val pendingMmsContentLocation: String?,
    @ColumnInfo(name = "pending_mms_size_bytes")
    val pendingMmsSizeBytes: Long,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

/**
 * Room-backed compose drafts (`compose_drafts`) persisted from `sms:`, `smsto:`, `mms:`,
 * `mmsto:`, `Intent.EXTRA_TEXT`, and `sms_body` intents as well as in-app composer edits.
 */
@Entity(
    tableName = "compose_drafts",
    indices = [
        Index(value = ["recipient_key"], unique = true),
        Index(value = ["updated_at_epoch_millis"]),
    ],
)
data class ComposeDraftEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "draft_id")
    val draftId: Long = 0L,
    @ColumnInfo(name = "recipient_key")
    val recipientKey: String,
    @ColumnInfo(name = "recipients_raw")
    val recipientsRaw: String,
    @ColumnInfo(name = "body_text")
    val bodyText: String,
    @ColumnInfo(name = "scheme")
    val scheme: String,
    @ColumnInfo(name = "subscription_id")
    val subscriptionId: Int,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Dao
interface InboundPduJournalDao {
    @Insert
    suspend fun insert(entry: InboundPduJournalEntity): Long

    @Query("SELECT * FROM inbound_pdu_journal WHERE journal_id = :journalId LIMIT 1")
    suspend fun getById(journalId: Long): InboundPduJournalEntity?

    @Query(
        """
        SELECT * FROM inbound_pdu_journal
        WHERE status = :pendingStatus
        ORDER BY created_at_epoch_millis ASC, journal_id ASC
        """,
    )
    suspend fun getPendingEntries(pendingStatus: String = JournalEntryStatus.PENDING): List<InboundPduJournalEntity>

    @Query("SELECT COUNT(*) FROM inbound_pdu_journal WHERE status = :pendingStatus")
    fun observePendingCount(pendingStatus: String = JournalEntryStatus.PENDING): Flow<Int>

    @Query(
        """
        UPDATE inbound_pdu_journal
        SET status = :committedStatus,
            provider_uri = :providerUri,
            raw_pdu_blob = NULL,
            last_error_type = NULL,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE journal_id = :journalId
        """,
    )
    suspend fun markCommittedAndPurgePdu(
        journalId: Long,
        providerUri: String,
        updatedAtEpochMillis: Long,
        committedStatus: String = JournalEntryStatus.COMMITTED,
    )

    @Query(
        """
        UPDATE inbound_pdu_journal
        SET attempt_count = attempt_count + 1,
            last_error_type = :errorType,
            status = :nextStatus,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE journal_id = :journalId
        """,
    )
    suspend fun recordAttemptFailure(
        journalId: Long,
        errorType: String,
        updatedAtEpochMillis: Long,
        nextStatus: String = JournalEntryStatus.PENDING,
    )
}

@Dao
interface OutboundQueueDao {
    @Insert
    suspend fun insert(entity: OutboundQueueEntity): Long

    @Query("SELECT * FROM outbound_queue WHERE queue_id = :queueId LIMIT 1")
    suspend fun getById(queueId: Long): OutboundQueueEntity?

    @Query("SELECT * FROM outbound_queue ORDER BY created_at_epoch_millis DESC, queue_id DESC")
    suspend fun getAll(): List<OutboundQueueEntity>

    @Query(
        """
        SELECT * FROM outbound_queue
        WHERE delivery_state IN (:states)
        ORDER BY created_at_epoch_millis ASC, queue_id ASC
        """,
    )
    suspend fun getByStates(states: List<String>): List<OutboundQueueEntity>

    @Query(
        """
        UPDATE outbound_queue
        SET delivery_state = :newState,
            attempt_count = :attemptCount,
            provider_uri = COALESCE(:providerUri, provider_uri),
            last_error_code = :lastErrorCode,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE queue_id = :queueId
        """,
    )
    suspend fun updateDeliveryState(
        queueId: Long,
        newState: String,
        attemptCount: Int,
        providerUri: String?,
        lastErrorCode: Int?,
        updatedAtEpochMillis: Long,
    )
}

@Dao
interface ThreadSummaryDao {
    @Query("SELECT * FROM thread_summaries ORDER BY last_message_epoch_millis DESC, thread_id DESC")
    fun observeAllThreads(): Flow<List<ThreadSummaryEntity>>

    @Query(
        """
        SELECT * FROM thread_summaries
        WHERE category = :category
        ORDER BY last_message_epoch_millis DESC, thread_id DESC
        """,
    )
    fun observeThreadsByCategory(category: String): Flow<List<ThreadSummaryEntity>>

    @Query(
        """
        SELECT * FROM thread_summaries
        WHERE is_otp = 1
        ORDER BY last_message_epoch_millis DESC, thread_id DESC
        """,
    )
    fun observeOtpThreads(): Flow<List<ThreadSummaryEntity>>

    @Query("SELECT * FROM thread_summaries ORDER BY last_message_epoch_millis DESC, thread_id DESC")
    suspend fun getAllSnapshot(): List<ThreadSummaryEntity>

    @Query("SELECT * FROM thread_summaries WHERE thread_id = :threadId LIMIT 1")
    suspend fun getByThreadId(threadId: Long): ThreadSummaryEntity?

    @Query("SELECT * FROM thread_summaries WHERE pending_mms_id = :mmsId LIMIT 1")
    suspend fun getByPendingMmsId(mmsId: Long): ThreadSummaryEntity?

    @Upsert
    suspend fun upsert(entity: ThreadSummaryEntity)

    @Upsert
    suspend fun upsertAll(entities: List<ThreadSummaryEntity>)

    @Query("DELETE FROM thread_summaries WHERE thread_id NOT IN (:activeThreadIds)")
    suspend fun deleteMissingThreads(activeThreadIds: List<Long>)

    @Query("DELETE FROM thread_summaries")
    suspend fun deleteAll()

    @Query(
        """
        UPDATE thread_summaries
        SET mms_download_state = :downloadState,
            snippet = :snippet,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE pending_mms_id = :mmsId
        """,
    )
    suspend fun updateMmsDownloadState(
        mmsId: Long,
        downloadState: String,
        snippet: String,
        updatedAtEpochMillis: Long,
    )

    @Transaction
    suspend fun reconcileAll(entities: List<ThreadSummaryEntity>) {
        if (entities.isEmpty()) {
            deleteAll()
        } else {
            deleteMissingThreads(entities.map { it.threadId })
            upsertAll(entities)
        }
    }
}

@Dao
interface ComposeDraftDao {
    @Query("SELECT * FROM compose_drafts WHERE draft_id = :draftId LIMIT 1")
    suspend fun getById(draftId: Long): ComposeDraftEntity?

    @Query("SELECT * FROM compose_drafts WHERE recipient_key = :recipientKey LIMIT 1")
    suspend fun getByRecipientKey(recipientKey: String): ComposeDraftEntity?

    @Query("SELECT * FROM compose_drafts ORDER BY updated_at_epoch_millis DESC, draft_id DESC LIMIT 1")
    suspend fun getLatestDraft(): ComposeDraftEntity?

    @Query("SELECT * FROM compose_drafts ORDER BY updated_at_epoch_millis DESC, draft_id DESC")
    fun observeAllDrafts(): Flow<List<ComposeDraftEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrReplace(entity: ComposeDraftEntity): Long

    @Query("DELETE FROM compose_drafts WHERE draft_id = :draftId")
    suspend fun deleteById(draftId: Long)
}
