package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.Transaction
import com.mysmsapp.privatesms.core.model.MmsAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MmsDirection
import com.mysmsapp.privatesms.core.model.MmsFailureReason
import com.mysmsapp.privatesms.core.model.MmsMessageMetadata
import com.mysmsapp.privatesms.core.model.MmsTransferState
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "mms_message_meta",
    indices = [
        Index(value = ["provider_mms_id"], unique = true),
        Index(value = ["thread_id"]),
        Index(value = ["transaction_id"])
    ]
)
data class MmsMessageMetaEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "provider_mms_id")
    val providerMmsId: Long,
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "subscription_id")
    val subscriptionId: Int,
    @ColumnInfo(name = "direction")
    val direction: String,
    @ColumnInfo(name = "transfer_state")
    val transferState: String,
    @ColumnInfo(name = "failure_reason")
    val failureReason: String,
    @ColumnInfo(name = "raw_error_code")
    val rawErrorCode: Int,
    @ColumnInfo(name = "message_size_bytes")
    val messageSizeBytes: Long,
    @ColumnInfo(name = "part_count")
    val partCount: Int,
    @ColumnInfo(name = "is_group_mms")
    val isGroupMms: Boolean,
    @ColumnInfo(name = "transaction_id")
    val transactionId: String?,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long,
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long
)

@Entity(
    tableName = "mms_attachment_meta",
    foreignKeys = [
        ForeignKey(
            entity = MmsMessageMetaEntity::class,
            parentColumns = ["provider_mms_id"],
            childColumns = ["provider_mms_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["provider_mms_id"]),
        Index(value = ["provider_part_id"], unique = true)
    ]
)
data class MmsAttachmentMetaEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "provider_mms_id")
    val providerMmsId: Long,
    @ColumnInfo(name = "provider_part_id")
    val providerPartId: Long,
    @ColumnInfo(name = "mime_type")
    val mimeType: String,
    @ColumnInfo(name = "size_bytes")
    val sizeBytes: Long
)

@Dao
interface MmsMetadataDao {
    @Query("SELECT * FROM mms_message_meta WHERE provider_mms_id = :providerMmsId LIMIT 1")
    suspend fun findByProviderMmsId(providerMmsId: Long): MmsMessageMetaEntity?

    @Query("SELECT * FROM mms_attachment_meta WHERE provider_mms_id = :providerMmsId ORDER BY provider_part_id ASC")
    suspend fun getAttachmentsForMessage(providerMmsId: Long): List<MmsAttachmentMetaEntity>

    @Query("SELECT * FROM mms_message_meta ORDER BY updated_at_millis DESC")
    fun observeAllMessages(): Flow<List<MmsMessageMetaEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessageMeta(entity: MmsMessageMetaEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAttachmentMeta(entities: List<MmsAttachmentMetaEntity>)

    @Query("DELETE FROM mms_attachment_meta WHERE provider_mms_id = :providerMmsId")
    suspend fun deleteAttachmentsForMessage(providerMmsId: Long)

    @Query("DELETE FROM mms_message_meta WHERE provider_mms_id = :providerMmsId")
    suspend fun deleteByProviderMmsId(providerMmsId: Long)

    @Transaction
    suspend fun replaceMessageAndAttachments(
        message: MmsMessageMetaEntity,
        attachments: List<MmsAttachmentMetaEntity>
    ) {
        val existing = findByProviderMmsId(message.providerMmsId)
        val toSave = if (existing != null) {
            message.copy(id = existing.id, createdAtMillis = existing.createdAtMillis)
        } else {
            message
        }
        upsertMessageMeta(toSave)
        deleteAttachmentsForMessage(message.providerMmsId)
        if (attachments.isNotEmpty()) {
            upsertAttachmentMeta(attachments)
        }
    }
}

interface MmsMetadataSyncRepository {
    suspend fun syncMetadata(metadata: MmsMessageMetadata)
    suspend fun updateTransferStatus(
        providerMmsId: Long,
        newState: MmsTransferState,
        failureReason: MmsFailureReason = MmsFailureReason.NONE,
        rawErrorCode: Int = 0,
        updatedAtMillis: Long = System.currentTimeMillis()
    )
    suspend fun removeMetadata(providerMmsId: Long)
    suspend fun getMetadata(providerMmsId: Long): MmsMessageMetadata?
}

object MmsMetadataSyncRepositoryFactory {
    fun createEncrypted(
        context: Context,
        keyProvider: DatabaseKeyProvider
    ): MmsMetadataSyncRepository {
        val db = PrivateSmsDatabase.buildEncrypted(context, keyProvider)
        return RoomMmsMetadataSyncRepository(db.mmsMetadataDao())
    }

    fun createInMemoryForTesting(context: Context): MmsMetadataSyncRepository {
        val db = Room.inMemoryDatabaseBuilder(
            context.applicationContext,
            PrivateSmsDatabase::class.java
        )
            .allowMainThreadQueries()
            .build()
        return RoomMmsMetadataSyncRepository(db.mmsMetadataDao())
    }
}

class RoomMmsMetadataSyncRepository(
    private val dao: MmsMetadataDao
) : MmsMetadataSyncRepository {

    override suspend fun syncMetadata(metadata: MmsMessageMetadata) {
        val entity = MmsMessageMetaEntity(
            providerMmsId = metadata.providerMmsId,
            threadId = metadata.threadId,
            subscriptionId = metadata.subscriptionId,
            direction = metadata.direction.name,
            transferState = metadata.transferState.name,
            failureReason = metadata.failureReason.name,
            rawErrorCode = metadata.rawErrorCode,
            messageSizeBytes = metadata.messageSizeBytes,
            partCount = metadata.partCount,
            isGroupMms = metadata.isGroupMms,
            transactionId = metadata.transactionId,
            createdAtMillis = metadata.timestampMillis,
            updatedAtMillis = metadata.timestampMillis
        )
        val attachmentEntities = metadata.attachments.map { part ->
            MmsAttachmentMetaEntity(
                providerMmsId = metadata.providerMmsId,
                providerPartId = part.providerPartId,
                mimeType = part.mimeType,
                sizeBytes = part.sizeBytes
            )
        }
        dao.replaceMessageAndAttachments(entity, attachmentEntities)
    }

    override suspend fun updateTransferStatus(
        providerMmsId: Long,
        newState: MmsTransferState,
        failureReason: MmsFailureReason,
        rawErrorCode: Int,
        updatedAtMillis: Long
    ) {
        val existing = dao.findByProviderMmsId(providerMmsId) ?: return
        dao.upsertMessageMeta(
            existing.copy(
                transferState = newState.name,
                failureReason = failureReason.name,
                rawErrorCode = rawErrorCode,
                updatedAtMillis = updatedAtMillis
            )
        )
    }

    override suspend fun removeMetadata(providerMmsId: Long) {
        dao.deleteByProviderMmsId(providerMmsId)
    }

    override suspend fun getMetadata(providerMmsId: Long): MmsMessageMetadata? {
        val entity = dao.findByProviderMmsId(providerMmsId) ?: return null
        val attachments = dao.getAttachmentsForMessage(providerMmsId).map {
            MmsAttachmentMetadata(
                providerPartId = it.providerPartId,
                mimeType = it.mimeType,
                sizeBytes = it.sizeBytes
            )
        }
        return MmsMessageMetadata(
            providerMmsId = entity.providerMmsId,
            threadId = entity.threadId,
            subscriptionId = entity.subscriptionId,
            direction = MmsDirection.valueOf(entity.direction),
            transferState = MmsTransferState.valueOf(entity.transferState),
            failureReason = MmsFailureReason.valueOf(entity.failureReason),
            rawErrorCode = entity.rawErrorCode,
            messageSizeBytes = entity.messageSizeBytes,
            partCount = entity.partCount,
            isGroupMms = entity.isGroupMms,
            transactionId = entity.transactionId,
            timestampMillis = entity.updatedAtMillis,
            attachments = attachments
        )
    }
}
