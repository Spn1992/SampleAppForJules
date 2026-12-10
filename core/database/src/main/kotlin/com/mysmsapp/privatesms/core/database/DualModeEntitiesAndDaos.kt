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
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Dual-mode message custody record stored inside encrypted `privatesms_encrypted.db` (SQLCipher).
 *
 * - **Active Inbox (`isTrashed = false`, `isVaulted = false`)**:
 *   Mirrors an active SMS or MMS row in Android's `TelephonyProvider` (`providerMessageId != null`).
 * - **30-Day Recycle Bin (`isTrashed = true`, `isVaulted = false`)**:
 *   Soft-hides the message from Inbox tabs and Search using a tombstone (`is_trashed`, `trashed_at`,
 *   `purge_after`) while keeping the underlying row intact in `TelephonyProvider` for 30 days so
 *   uninstalling or changing default SMS apps never loses recently trashed messages.
 * - **Private Conversations (`isVaulted = true`, `providerMessageId = null`)**:
 *   Marks a message whose full SMS or MMS (`pdu`, `addr`, SMIL/text `part`, and Tink-encrypted
 *   `_data` attachment blobs) has been archived inside SQLCipher + Tink and deleted from
 *   `TelephonyProvider`. Exempt from `ContentObserver` provider-absence pruning.
 */
@Entity(
    tableName = "dual_mode_message_meta",
    indices = [
        Index(
            name = "index_dual_mode_message_meta_protocol_provider_id",
            value = ["protocol", "provider_message_id"],
            unique = true,
        ),
        Index(
            name = "index_dual_mode_message_meta_trash_purge",
            value = ["is_trashed", "purge_after"],
        ),
        Index(
            name = "index_dual_mode_message_meta_vault_conversation",
            value = ["is_vaulted", "conversation_key"],
        ),
        Index(
            name = "index_dual_mode_message_meta_received_at",
            value = ["received_at"],
        ),
        Index(
            name = "index_dual_mode_message_meta_restore_fingerprint",
            value = ["restore_fingerprint"],
        ),
    ],
)
data class DualModeMessageMetaEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "message_id")
    val messageId: Long = 0L,
    @ColumnInfo(name = "protocol")
    val protocol: String,
    @ColumnInfo(name = "provider_message_id")
    val providerMessageId: Long?,
    @ColumnInfo(name = "system_thread_id")
    val systemThreadId: Long,
    @ColumnInfo(name = "conversation_key")
    val conversationKey: String,
    @ColumnInfo(name = "sender_address")
    val senderAddress: String,
    @ColumnInfo(name = "display_title")
    val displayTitle: String,
    @ColumnInfo(name = "preview_snippet")
    val previewSnippet: String,
    @ColumnInfo(name = "sub_id")
    val subId: Int,
    @ColumnInfo(name = "received_at")
    val receivedAtEpochMillis: Long,
    @ColumnInfo(name = "sent_at")
    val sentAtEpochMillis: Long,
    @ColumnInfo(name = "is_read")
    val isRead: Boolean,
    @ColumnInfo(name = "is_starred")
    val isStarred: Boolean,
    @ColumnInfo(name = "restore_fingerprint")
    val restoreFingerprint: String,
    @ColumnInfo(name = "is_trashed")
    val isTrashed: Boolean,
    @ColumnInfo(name = "trashed_at")
    val trashedAtEpochMillis: Long?,
    @ColumnInfo(name = "purge_after")
    val purgeAfterEpochMillis: Long?,
    @ColumnInfo(name = "is_vaulted")
    val isVaulted: Boolean,
    @ColumnInfo(name = "vaulted_at")
    val vaultedAtEpochMillis: Long?,
    @ColumnInfo(name = "attachment_count")
    val attachmentCount: Int,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

/**
 * Full SQLCipher snapshot of a vaulted `Telephony.Sms` row so cleartext rows can be deleted from
 * `content://sms` and later re-materialized without loss if the user unvaults the conversation.
 */
@Entity(
    tableName = "vault_sms_envelopes",
    foreignKeys = [
        ForeignKey(
            entity = DualModeMessageMetaEntity::class,
            parentColumns = ["message_id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class VaultSmsEnvelopeEntity(
    @PrimaryKey
    @ColumnInfo(name = "message_id")
    val messageId: Long,
    @ColumnInfo(name = "original_provider_sms_id")
    val originalProviderSmsId: Long,
    @ColumnInfo(name = "original_thread_id")
    val originalThreadId: Long,
    @ColumnInfo(name = "address")
    val address: String,
    @ColumnInfo(name = "person")
    val person: Int?,
    @ColumnInfo(name = "date_epoch_millis")
    val dateEpochMillis: Long,
    @ColumnInfo(name = "date_sent_epoch_millis")
    val dateSentEpochMillis: Long,
    @ColumnInfo(name = "protocol_code")
    val protocolCode: Int?,
    @ColumnInfo(name = "read_flag")
    val readFlag: Int,
    @ColumnInfo(name = "status_code")
    val statusCode: Int,
    @ColumnInfo(name = "message_type")
    val messageType: Int,
    @ColumnInfo(name = "reply_path_present")
    val replyPathPresent: Int?,
    @ColumnInfo(name = "subject")
    val subject: String?,
    @ColumnInfo(name = "body")
    val body: String,
    @ColumnInfo(name = "service_center")
    val serviceCenter: String?,
    @ColumnInfo(name = "locked")
    val locked: Int,
    @ColumnInfo(name = "error_code")
    val errorCode: Int,
    @ColumnInfo(name = "sub_id")
    val subId: Int,
    @ColumnInfo(name = "creator_package")
    val creatorPackage: String?,
    @ColumnInfo(name = "seen")
    val seen: Int,
)

/**
 * Full SQLCipher snapshot of a vaulted `Telephony.Mms` (`pdu` table) row.
 * Timestamps are stored as normalized millisecond `EpochMillis` and divided by `1000L` when
 * re-materialized into `content://mms`.
 */
@Entity(
    tableName = "vault_mms_pdu",
    foreignKeys = [
        ForeignKey(
            entity = DualModeMessageMetaEntity::class,
            parentColumns = ["message_id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class VaultMmsPduEntity(
    @PrimaryKey
    @ColumnInfo(name = "message_id")
    val messageId: Long,
    @ColumnInfo(name = "original_provider_mms_id")
    val originalProviderMmsId: Long,
    @ColumnInfo(name = "original_thread_id")
    val originalThreadId: Long,
    @ColumnInfo(name = "date_epoch_millis")
    val dateEpochMillis: Long,
    @ColumnInfo(name = "date_sent_epoch_millis")
    val dateSentEpochMillis: Long,
    @ColumnInfo(name = "message_box")
    val messageBox: Int,
    @ColumnInfo(name = "read_flag")
    val readFlag: Int,
    @ColumnInfo(name = "seen")
    val seen: Int,
    @ColumnInfo(name = "mms_message_id")
    val mmsMessageId: String?,
    @ColumnInfo(name = "subject")
    val subject: String?,
    @ColumnInfo(name = "subject_charset")
    val subjectCharset: Int?,
    @ColumnInfo(name = "content_type")
    val contentType: String?,
    @ColumnInfo(name = "content_location")
    val contentLocation: String?,
    @ColumnInfo(name = "expiry")
    val expiry: Long?,
    @ColumnInfo(name = "message_class")
    val messageClass: String?,
    @ColumnInfo(name = "message_type_pdu")
    val messageTypePdu: Int?,
    @ColumnInfo(name = "mms_version")
    val mmsVersion: Int?,
    @ColumnInfo(name = "message_size")
    val messageSize: Long?,
    @ColumnInfo(name = "priority")
    val priority: Int?,
    @ColumnInfo(name = "read_report")
    val readReport: Int?,
    @ColumnInfo(name = "report_allowed")
    val reportAllowed: Int?,
    @ColumnInfo(name = "response_status")
    val responseStatus: Int?,
    @ColumnInfo(name = "status")
    val status: Int?,
    @ColumnInfo(name = "transaction_id")
    val transactionId: String?,
    @ColumnInfo(name = "delivery_report")
    val deliveryReport: Int?,
    @ColumnInfo(name = "locked")
    val locked: Int,
    @ColumnInfo(name = "sub_id")
    val subId: Int,
    @ColumnInfo(name = "creator_package")
    val creatorPackage: String?,
    @ColumnInfo(name = "text_only")
    val textOnly: Int,
)

/**
 * Vaulted `Telephony.Mms.Addr` rows (`FROM`, `TO`, `CC`, `BCC`) associated with a `VaultMmsPduEntity`.
 */
@Entity(
    tableName = "vault_mms_addr",
    foreignKeys = [
        ForeignKey(
            entity = DualModeMessageMetaEntity::class,
            parentColumns = ["message_id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(name = "index_vault_mms_addr_message_id", value = ["message_id"]),
    ],
)
data class VaultMmsAddrEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "vault_addr_id")
    val vaultAddrId: Long = 0L,
    @ColumnInfo(name = "message_id")
    val messageId: Long,
    @ColumnInfo(name = "address")
    val address: String,
    @ColumnInfo(name = "addr_type")
    val addrType: Int,
    @ColumnInfo(name = "charset")
    val charset: Int,
    @ColumnInfo(name = "contact_id")
    val contactId: Long?,
)

/**
 * Vaulted `Telephony.Mms.Part` rows preserving SMIL presentation markup, inline text captions,
 * part headers, and references to Tink `StreamingAead` encrypted `_data` attachment blobs on disk.
 */
@Entity(
    tableName = "vault_mms_parts",
    foreignKeys = [
        ForeignKey(
            entity = DualModeMessageMetaEntity::class,
            parentColumns = ["message_id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(name = "index_vault_mms_parts_message_seq", value = ["message_id", "seq"]),
    ],
)
data class VaultMmsPartEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "vault_part_id")
    val vaultPartId: Long = 0L,
    @ColumnInfo(name = "message_id")
    val messageId: Long,
    @ColumnInfo(name = "original_part_id")
    val originalPartId: Long,
    @ColumnInfo(name = "seq")
    val seq: Int,
    @ColumnInfo(name = "content_type")
    val contentType: String,
    @ColumnInfo(name = "name")
    val name: String?,
    @ColumnInfo(name = "charset")
    val charset: Int?,
    @ColumnInfo(name = "content_disposition")
    val contentDisposition: String?,
    @ColumnInfo(name = "file_name")
    val fileName: String?,
    @ColumnInfo(name = "content_id")
    val contentId: String?,
    @ColumnInfo(name = "content_location")
    val contentLocation: String?,
    @ColumnInfo(name = "content_type_start")
    val contentTypeStart: Int?,
    @ColumnInfo(name = "content_type_type")
    val contentTypeType: String?,
    @ColumnInfo(name = "inline_text")
    val inlineText: String?,
    @ColumnInfo(name = "encrypted_blob_rel_path")
    val encryptedBlobRelativePath: String?,
    @ColumnInfo(name = "plaintext_sha256")
    val plaintextSha256Hex: String,
    @ColumnInfo(name = "plaintext_byte_size")
    val plaintextByteSize: Long,
)

@Dao
interface MessageMetaDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: DualModeMessageMetaEntity): Long

    @Update
    suspend fun update(entity: DualModeMessageMetaEntity)

    @Query("SELECT * FROM dual_mode_message_meta WHERE message_id = :messageId LIMIT 1")
    suspend fun getById(messageId: Long): DualModeMessageMetaEntity?

    @Query(
        "SELECT * FROM dual_mode_message_meta WHERE protocol = :protocol AND provider_message_id = :providerMessageId LIMIT 1",
    )
    suspend fun getByProviderId(protocol: String, providerMessageId: Long): DualModeMessageMetaEntity?

    @Query("SELECT * FROM dual_mode_message_meta WHERE restore_fingerprint = :fingerprint LIMIT 1")
    suspend fun getByRestoreFingerprint(fingerprint: String): DualModeMessageMetaEntity?

    @Query("SELECT * FROM dual_mode_message_meta ORDER BY received_at DESC")
    suspend fun getAll(): List<DualModeMessageMetaEntity>

    /**
     * Active Inbox stream: strictly excludes both soft-deleted Recycle Bin rows (`is_trashed = 1`)
     * and migrated Private Vault rows (`is_vaulted = 1`) (`Requirement 2`, `SPEC.md` Section 4.15 & 6).
     */
    @Query(
        "SELECT * FROM dual_mode_message_meta WHERE is_trashed = 0 AND is_vaulted = 0 ORDER BY received_at DESC",
    )
    fun observeActiveInboxMessages(): Flow<List<DualModeMessageMetaEntity>>

    @Query(
        "SELECT * FROM dual_mode_message_meta WHERE is_trashed = 0 AND is_vaulted = 0 ORDER BY received_at DESC",
    )
    suspend fun getActiveInboxMessages(): List<DualModeMessageMetaEntity>

    /**
     * Offline Search query: strictly filters out both soft-deleted Recycle Bin rows (`is_trashed = 1`)
     * and Private Vault rows (`is_vaulted = 1`).
     */
    @Query(
        """
        SELECT * FROM dual_mode_message_meta
        WHERE is_trashed = 0
          AND is_vaulted = 0
          AND (
              display_title LIKE '%' || :query || '%'
              OR sender_address LIKE '%' || :query || '%'
              OR preview_snippet LIKE '%' || :query || '%'
          )
        ORDER BY received_at DESC
        """,
    )
    suspend fun searchActiveInboxMessages(query: String): List<DualModeMessageMetaEntity>

    @Query(
        "SELECT * FROM dual_mode_message_meta WHERE is_trashed = 1 AND is_vaulted = 0 ORDER BY trashed_at DESC, received_at DESC",
    )
    fun observeRecycleBinMessages(): Flow<List<DualModeMessageMetaEntity>>

    @Query(
        "SELECT * FROM dual_mode_message_meta WHERE is_trashed = 1 AND is_vaulted = 0 ORDER BY trashed_at DESC, received_at DESC",
    )
    suspend fun getRecycleBinMessages(): List<DualModeMessageMetaEntity>

    @Query(
        """
        SELECT * FROM dual_mode_message_meta
        WHERE is_trashed = 1
          AND is_vaulted = 0
          AND purge_after IS NOT NULL
          AND purge_after <= :nowEpochMillis
        ORDER BY purge_after ASC
        """,
    )
    suspend fun getExpiredRecycleBinMessages(nowEpochMillis: Long): List<DualModeMessageMetaEntity>

    @Query("SELECT * FROM dual_mode_message_meta WHERE is_vaulted = 1 ORDER BY received_at DESC")
    fun observeVaultedMessages(): Flow<List<DualModeMessageMetaEntity>>

    @Query("SELECT * FROM dual_mode_message_meta WHERE is_vaulted = 1 ORDER BY received_at DESC")
    suspend fun getVaultedMessages(): List<DualModeMessageMetaEntity>

    @Query(
        "SELECT * FROM dual_mode_message_meta WHERE conversation_key = :conversationKey AND is_vaulted = 0 ORDER BY received_at ASC",
    )
    suspend fun getNonVaultedByConversation(conversationKey: String): List<DualModeMessageMetaEntity>

    @Query(
        "SELECT * FROM dual_mode_message_meta WHERE conversation_key = :conversationKey AND is_vaulted = 1 ORDER BY received_at ASC",
    )
    suspend fun getVaultedByConversation(conversationKey: String): List<DualModeMessageMetaEntity>

    @Query(
        """
        UPDATE dual_mode_message_meta
        SET is_trashed = 1,
            trashed_at = :trashedAtEpochMillis,
            purge_after = :purgeAfterEpochMillis,
            updated_at_epoch_millis = :trashedAtEpochMillis
        WHERE message_id IN (:messageIds) AND is_vaulted = 0
        """,
    )
    suspend fun markTrashedByIds(
        messageIds: List<Long>,
        trashedAtEpochMillis: Long,
        purgeAfterEpochMillis: Long,
    ): Int

    @Query(
        """
        UPDATE dual_mode_message_meta
        SET is_trashed = 1,
            trashed_at = :trashedAtEpochMillis,
            purge_after = :purgeAfterEpochMillis,
            updated_at_epoch_millis = :trashedAtEpochMillis
        WHERE conversation_key = :conversationKey AND is_vaulted = 0
        """,
    )
    suspend fun markConversationTrashed(
        conversationKey: String,
        trashedAtEpochMillis: Long,
        purgeAfterEpochMillis: Long,
    ): Int

    @Query(
        """
        UPDATE dual_mode_message_meta
        SET is_trashed = 0,
            trashed_at = NULL,
            purge_after = NULL,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE message_id IN (:messageIds) AND is_trashed = 1 AND is_vaulted = 0
        """,
    )
    suspend fun restoreFromTrashByIds(
        messageIds: List<Long>,
        updatedAtEpochMillis: Long,
    ): Int

    @Query(
        """
        UPDATE dual_mode_message_meta
        SET is_trashed = 0,
            trashed_at = NULL,
            purge_after = NULL,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE conversation_key = :conversationKey AND is_trashed = 1 AND is_vaulted = 0
        """,
    )
    suspend fun restoreConversationFromTrash(
        conversationKey: String,
        updatedAtEpochMillis: Long,
    ): Int

    @Query("DELETE FROM dual_mode_message_meta WHERE message_id IN (:messageIds)")
    suspend fun deleteByIds(messageIds: List<Long>): Int
}

data class StagedVaultMessageCommit(
    val updatedMeta: DualModeMessageMetaEntity,
    val smsEnvelope: VaultSmsEnvelopeEntity? = null,
    val mmsPdu: VaultMmsPduEntity? = null,
    val mmsAddresses: List<VaultMmsAddrEntity> = emptyList(),
    val mmsParts: List<VaultMmsPartEntity> = emptyList(),
)

data class RestoredProviderMessageCommit(
    val messageId: Long,
    val newProviderMessageId: Long,
    val newSystemThreadId: Long,
    val updatedAtEpochMillis: Long,
)

@Dao
interface VaultEnvelopeDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSmsEnvelope(entity: VaultSmsEnvelopeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMmsPdu(entity: VaultMmsPduEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMmsAddresses(entities: List<VaultMmsAddrEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMmsParts(entities: List<VaultMmsPartEntity>)

    @Update
    suspend fun updateMessageMeta(entity: DualModeMessageMetaEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMessageMeta(entity: DualModeMessageMetaEntity): Long

    @Query("SELECT * FROM vault_sms_envelopes WHERE message_id = :messageId LIMIT 1")
    suspend fun getSmsEnvelope(messageId: Long): VaultSmsEnvelopeEntity?

    @Query("SELECT * FROM vault_mms_pdu WHERE message_id = :messageId LIMIT 1")
    suspend fun getMmsPdu(messageId: Long): VaultMmsPduEntity?

    @Query("SELECT * FROM vault_mms_addr WHERE message_id = :messageId ORDER BY vault_addr_id ASC")
    suspend fun getMmsAddresses(messageId: Long): List<VaultMmsAddrEntity>

    @Query("SELECT * FROM vault_mms_parts WHERE message_id = :messageId ORDER BY seq ASC, vault_part_id ASC")
    suspend fun getMmsParts(messageId: Long): List<VaultMmsPartEntity>

    @Query("DELETE FROM vault_sms_envelopes WHERE message_id = :messageId")
    suspend fun deleteSmsEnvelope(messageId: Long)

    @Query("DELETE FROM vault_mms_pdu WHERE message_id = :messageId")
    suspend fun deleteMmsPdu(messageId: Long)

    @Query("DELETE FROM vault_mms_addr WHERE message_id = :messageId")
    suspend fun deleteMmsAddresses(messageId: Long)

    @Query("DELETE FROM vault_mms_parts WHERE message_id = :messageId")
    suspend fun deleteMmsParts(messageId: Long)

    @Query(
        """
        UPDATE dual_mode_message_meta
        SET is_vaulted = 0,
            vaulted_at = NULL,
            provider_message_id = :newProviderMessageId,
            system_thread_id = :newSystemThreadId,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE message_id = :messageId
        """,
    )
    suspend fun markMessageRestoredToProvider(
        messageId: Long,
        newProviderMessageId: Long,
        newSystemThreadId: Long,
        updatedAtEpochMillis: Long,
    )

    /**
     * Atomically commits all snapshotted SMS and MMS (`pdu`, `addr`, `part`) envelopes into
     * SQLCipher and transitions their `message_meta` records to `is_vaulted = 1` (`provider_message_id = NULL`).
     *
     * Must complete BEFORE any row is deleted from `TelephonyProvider` (`Guardrail 2`).
     */
    @Transaction
    suspend fun commitVaultMigrationBatch(commits: List<StagedVaultMessageCommit>) {
        for (item in commits) {
            updateMessageMeta(item.updatedMeta)
            deleteSmsEnvelope(item.updatedMeta.messageId)
            deleteMmsPdu(item.updatedMeta.messageId)
            deleteMmsAddresses(item.updatedMeta.messageId)
            deleteMmsParts(item.updatedMeta.messageId)

            if (item.smsEnvelope != null) {
                upsertSmsEnvelope(item.smsEnvelope)
            }
            if (item.mmsPdu != null) {
                upsertMmsPdu(item.mmsPdu)
                if (item.mmsAddresses.isNotEmpty()) {
                    insertMmsAddresses(item.mmsAddresses)
                }
                if (item.mmsParts.isNotEmpty()) {
                    insertMmsParts(item.mmsParts)
                }
            }
        }
    }

    /**
     * Inserts a newly restored vaulted message directly from an E2E encrypted `.psmsbak` backup
     * into SQLCipher vault custody without writing cleartext to `TelephonyProvider`.
     */
    @Transaction
    suspend fun insertRestoredVaultMessage(
        meta: DualModeMessageMetaEntity,
        smsBuilder: ((Long) -> VaultSmsEnvelopeEntity)? = null,
        mmsPduBuilder: ((Long) -> VaultMmsPduEntity)? = null,
        mmsAddressesBuilder: ((Long) -> List<VaultMmsAddrEntity>)? = null,
        mmsPartsBuilder: ((Long) -> List<VaultMmsPartEntity>)? = null,
    ): Long {
        val insertedId = insertMessageMeta(meta)
        if (smsBuilder != null) {
            upsertSmsEnvelope(smsBuilder(insertedId))
        }
        if (mmsPduBuilder != null) {
            upsertMmsPdu(mmsPduBuilder(insertedId))
            val addrs = mmsAddressesBuilder?.invoke(insertedId).orEmpty()
            if (addrs.isNotEmpty()) insertMmsAddresses(addrs)
            val parts = mmsPartsBuilder?.invoke(insertedId).orEmpty()
            if (parts.isNotEmpty()) insertMmsParts(parts)
        }
        return insertedId
    }

    /**
     * Atomically clears vault envelope rows and restores active `TelephonyProvider` bindings in
     * SQLCipher ONLY AFTER all SMS/MMS rows and attachments have been re-materialized into
     * `TelephonyProvider`.
     */
    @Transaction
    suspend fun commitUnvaultBatch(restoredItems: List<RestoredProviderMessageCommit>) {
        for (item in restoredItems) {
            deleteSmsEnvelope(item.messageId)
            deleteMmsParts(item.messageId)
            deleteMmsAddresses(item.messageId)
            deleteMmsPdu(item.messageId)
            markMessageRestoredToProvider(
                messageId = item.messageId,
                newProviderMessageId = item.newProviderMessageId,
                newSystemThreadId = item.newSystemThreadId,
                updatedAtEpochMillis = item.updatedAtEpochMillis,
            )
        }
    }
}
