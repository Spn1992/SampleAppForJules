package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsEnvelope

class DatabaseTypeConverters {
    @TypeConverter
    fun fromStorageState(state: MessageStorageState?): String? = state?.name

    @TypeConverter
    fun toStorageState(value: String?): MessageStorageState? = value?.let { MessageStorageState.valueOf(it) }

    @TypeConverter
    fun fromProtocol(protocol: MessageProtocol?): String? = protocol?.name

    @TypeConverter
    fun toProtocol(value: String?): MessageProtocol? = value?.let { MessageProtocol.valueOf(it) }
}

/**
 * Core message metadata entity (`MessageMeta` in `SPEC.md` Section 6).
 *
 * Active inbox messages stay in [MessageStorageState.PROVIDER_BACKED] with `providerMessageId`
 * pointing to `TelephonyProvider` (which holds the canonical body/media).
 * Hidden messages transition to [MessageStorageState.VAULT_OWNED] or [MessageStorageState.TRASH_OWNED]
 * with `providerMessageId = null` once `TelephonyProvider` cleartext rows are deleted.
 */
@Entity(
    tableName = "message_meta",
    indices = [
        Index(value = ["storage_state", "timestamp_millis"]),
        Index(value = ["timestamp_millis"]),
        Index(value = ["thread_id", "storage_state"]),
        Index(value = ["protocol", "provider_message_id"]),
        Index(value = ["purge_eligible_at_millis"]),
        Index(value = ["storage_state", "sim_slot"]),
        Index(value = ["storage_state", "address"]),
        Index(value = ["storage_state", "origin_before_trash"]),
        Index(value = ["storage_state", "purge_eligible_at_millis"]),
        Index(value = ["storage_state", "message_meta_id"]),
        Index(value = ["storage_state", "trashed_at_millis", "timestamp_millis"]),
        Index(value = ["protocol", "provider_message_id", "storage_state"]),
        Index(value = ["storage_state", "normalized_address", "timestamp_millis"]),
        Index(value = ["storage_state", "thread_id"]),
        Index(value = ["storage_state", "is_outbound", "timestamp_millis"]),
        Index(value = ["storage_state", "thread_id", "timestamp_millis"]),
        Index(value = ["thread_id", "normalized_address"]),
        Index(value = ["storage_state", "is_read", "protocol", "provider_message_id"]),
        Index(value = ["storage_state", "protocol", "normalized_address", "message_meta_id"]),
    ],
)
data class MessageMetaEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long = 0L,
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "address", collate = ColumnInfo.NOCASE)
    val address: String,
    @ColumnInfo(name = "protocol")
    val protocol: MessageProtocol,
    @ColumnInfo(name = "provider_message_id")
    val providerMessageId: Long?,
    @ColumnInfo(name = "storage_state")
    val storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    @ColumnInfo(name = "origin_before_trash")
    val originBeforeTrash: MessageStorageState? = null,
    @ColumnInfo(name = "timestamp_millis")
    val timestampMillis: Long,
    @ColumnInfo(name = "is_read")
    val isRead: Boolean,
    @ColumnInfo(name = "display_title")
    val displayTitle: String,
    @ColumnInfo(name = "preview_summary")
    val previewSummary: String,
    @ColumnInfo(name = "attachment_count")
    val attachmentCount: Int = 0,
    @ColumnInfo(name = "mms_photo_count")
    val mmsPhotoCount: Int = 0,
    @ColumnInfo(name = "trashed_at_millis")
    val trashedAtMillis: Long? = null,
    @ColumnInfo(name = "purge_eligible_at_millis")
    val purgeEligibleAtMillis: Long? = null,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long,
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long,
    @ColumnInfo(name = "subscription_id")
    val subscriptionId: Int? = null,
    @ColumnInfo(name = "sim_slot")
    val simSlot: Int? = null,
    @ColumnInfo(name = "normalized_address", defaultValue = "''")
    val normalizedAddress: String = SenderAddressNormalizer.DEFAULT.normalize(address),
    @ColumnInfo(name = "is_outbound")
    val isOutbound: Boolean? = null,
) {
    fun toDomainModel(): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = messageMetaId,
            threadId = threadId,
            address = address,
            protocol = protocol,
            providerMessageId = providerMessageId,
            storageState = storageState,
            originBeforeTrash = originBeforeTrash,
            timestampMillis = timestampMillis,
            isRead = isRead,
            displayTitle = displayTitle,
            previewSummary = previewSummary,
            attachmentCount = attachmentCount,
            mmsPhotoCount = mmsPhotoCount,
            trashedAtMillis = trashedAtMillis,
            purgeEligibleAtMillis = purgeEligibleAtMillis,
            subscriptionId = subscriptionId,
            simSlot = simSlot,
            isOutbound = isOutbound,
        )
}

/**
 * Full-column snapshot of `Telephony.Sms` stored inside SQLCipher exclusively while a message
 * is in `VAULT_OWNED` or `TRASH_OWNED`.
 */
@Entity(
    tableName = "archived_sms_envelope",
    foreignKeys = [
        ForeignKey(
            entity = MessageMetaEntity::class,
            parentColumns = ["message_meta_id"],
            childColumns = ["message_meta_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["message_meta_id"], unique = true)],
)
data class ArchivedSmsEnvelopeEntity(
    @PrimaryKey
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "original_provider_id")
    val originalProviderId: Long,
    @ColumnInfo(name = "original_thread_id")
    val originalThreadId: Long,
    @ColumnInfo(name = "address")
    val address: String,
    @ColumnInfo(name = "body")
    val body: String,
    @ColumnInfo(name = "date_millis")
    val dateMillis: Long,
    @ColumnInfo(name = "date_sent_millis")
    val dateSentMillis: Long,
    @ColumnInfo(name = "sms_type")
    val smsType: Int,
    @ColumnInfo(name = "read")
    val read: Boolean,
    @ColumnInfo(name = "seen")
    val seen: Boolean,
    @ColumnInfo(name = "status")
    val status: Int,
    @ColumnInfo(name = "subject")
    val subject: String?,
    @ColumnInfo(name = "service_center")
    val serviceCenter: String?,
    @ColumnInfo(name = "protocol_id")
    val protocolId: Int?,
    @ColumnInfo(name = "reply_path_present")
    val replyPathPresent: Boolean,
    @ColumnInfo(name = "locked")
    val locked: Boolean,
    @ColumnInfo(name = "sub_id")
    val subId: Int,
    @ColumnInfo(name = "error_code")
    val errorCode: Int,
    @ColumnInfo(name = "creator")
    val creator: String?,
    @ColumnInfo(name = "person")
    val person: Int?,
) {
    fun toDomainEnvelope(): SmsEnvelope =
        SmsEnvelope(
            originalProviderId = originalProviderId,
            originalThreadId = originalThreadId,
            address = address,
            body = body,
            dateMillis = dateMillis,
            dateSentMillis = dateSentMillis,
            smsType = smsType,
            read = read,
            seen = seen,
            status = status,
            subject = subject,
            serviceCenter = serviceCenter,
            protocolId = protocolId,
            replyPathPresent = replyPathPresent,
            locked = locked,
            subId = subId,
            errorCode = errorCode,
            creator = creator,
            person = person,
        )

    companion object {
        fun fromDomain(
            messageMetaId: Long,
            envelope: SmsEnvelope,
        ): ArchivedSmsEnvelopeEntity =
            ArchivedSmsEnvelopeEntity(
                messageMetaId = messageMetaId,
                originalProviderId = envelope.originalProviderId,
                originalThreadId = envelope.originalThreadId,
                address = envelope.address,
                body = envelope.body,
                dateMillis = envelope.dateMillis,
                dateSentMillis = envelope.dateSentMillis,
                smsType = envelope.smsType,
                read = envelope.read,
                seen = envelope.seen,
                status = envelope.status,
                subject = envelope.subject,
                serviceCenter = envelope.serviceCenter,
                protocolId = envelope.protocolId,
                replyPathPresent = envelope.replyPathPresent,
                locked = envelope.locked,
                subId = envelope.subId,
                errorCode = envelope.errorCode,
                creator = envelope.creator,
                person = envelope.person,
            )
    }
}

/**
 * Full-column snapshot of `Telephony.Mms` (`pdu` table) stored inside SQLCipher while
 * an MMS message is `VAULT_OWNED` or `TRASH_OWNED`.
 */
@Entity(
    tableName = "archived_mms_pdu",
    foreignKeys = [
        ForeignKey(
            entity = MessageMetaEntity::class,
            parentColumns = ["message_meta_id"],
            childColumns = ["message_meta_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["message_meta_id"], unique = true)],
)
data class ArchivedMmsPduEntity(
    @PrimaryKey
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "original_pdu_id")
    val originalPduId: Long,
    @ColumnInfo(name = "original_thread_id")
    val originalThreadId: Long,
    @ColumnInfo(name = "msg_box")
    val msgBox: Int,
    @ColumnInfo(name = "date_seconds")
    val dateSeconds: Long,
    @ColumnInfo(name = "date_sent_seconds")
    val dateSentSeconds: Long,
    @ColumnInfo(name = "read")
    val read: Boolean,
    @ColumnInfo(name = "seen")
    val seen: Boolean,
    @ColumnInfo(name = "m_id")
    val messageIdHeader: String?,
    @ColumnInfo(name = "sub")
    val subject: String?,
    @ColumnInfo(name = "sub_cs")
    val subjectCharset: Int?,
    @ColumnInfo(name = "ct_t")
    val contentType: String,
    @ColumnInfo(name = "ct_l")
    val contentLocation: String?,
    @ColumnInfo(name = "exp")
    val expiry: Long?,
    @ColumnInfo(name = "m_cls")
    val messageClass: String?,
    @ColumnInfo(name = "m_type")
    val pduMessageType: Int,
    @ColumnInfo(name = "v")
    val mmsVersion: Int,
    @ColumnInfo(name = "m_size")
    val messageSize: Long?,
    @ColumnInfo(name = "pri")
    val priority: Int,
    @ColumnInfo(name = "rr")
    val readReport: Int?,
    @ColumnInfo(name = "rpt_a")
    val reportAllowed: Int?,
    @ColumnInfo(name = "resp_st")
    val responseStatus: Int?,
    @ColumnInfo(name = "st")
    val status: Int?,
    @ColumnInfo(name = "tr_id")
    val transactionId: String?,
    @ColumnInfo(name = "retr_st")
    val retrieveStatus: Int?,
    @ColumnInfo(name = "retr_txt")
    val retrieveText: String?,
    @ColumnInfo(name = "retr_txt_cs")
    val retrieveTextCharset: Int?,
    @ColumnInfo(name = "read_status")
    val readStatus: Int?,
    @ColumnInfo(name = "ct_cls")
    val contentClass: Int?,
    @ColumnInfo(name = "resp_txt")
    val responseText: String?,
    @ColumnInfo(name = "d_tm")
    val deliveryTime: Long?,
    @ColumnInfo(name = "d_rpt")
    val deliveryReport: Int?,
    @ColumnInfo(name = "locked")
    val locked: Boolean,
    @ColumnInfo(name = "sub_id")
    val subId: Int,
    @ColumnInfo(name = "text_only")
    val textOnly: Boolean,
    @ColumnInfo(name = "creator")
    val creator: String?,
) {
    fun toDomainHeader(): MmsPduHeader =
        MmsPduHeader(
            originalPduId = originalPduId,
            originalThreadId = originalThreadId,
            msgBox = msgBox,
            dateSeconds = dateSeconds,
            dateSentSeconds = dateSentSeconds,
            read = read,
            seen = seen,
            messageIdHeader = messageIdHeader,
            subject = subject,
            subjectCharset = subjectCharset,
            contentType = contentType,
            contentLocation = contentLocation,
            expiry = expiry,
            messageClass = messageClass,
            pduMessageType = pduMessageType,
            mmsVersion = mmsVersion,
            messageSize = messageSize,
            priority = priority,
            readReport = readReport,
            reportAllowed = reportAllowed,
            responseStatus = responseStatus,
            status = status,
            transactionId = transactionId,
            retrieveStatus = retrieveStatus,
            retrieveText = retrieveText,
            retrieveTextCharset = retrieveTextCharset,
            readStatus = readStatus,
            contentClass = contentClass,
            responseText = responseText,
            deliveryTime = deliveryTime,
            deliveryReport = deliveryReport,
            locked = locked,
            subId = subId,
            textOnly = textOnly,
            creator = creator,
        )

    companion object {
        fun fromDomain(
            messageMetaId: Long,
            header: MmsPduHeader,
        ): ArchivedMmsPduEntity =
            ArchivedMmsPduEntity(
                messageMetaId = messageMetaId,
                originalPduId = header.originalPduId,
                originalThreadId = header.originalThreadId,
                msgBox = header.msgBox,
                dateSeconds = header.dateSeconds,
                dateSentSeconds = header.dateSentSeconds,
                read = header.read,
                seen = header.seen,
                messageIdHeader = header.messageIdHeader,
                subject = header.subject,
                subjectCharset = header.subjectCharset,
                contentType = header.contentType,
                contentLocation = header.contentLocation,
                expiry = header.expiry,
                messageClass = header.messageClass,
                pduMessageType = header.pduMessageType,
                mmsVersion = header.mmsVersion,
                messageSize = header.messageSize,
                priority = header.priority,
                readReport = header.readReport,
                reportAllowed = header.reportAllowed,
                responseStatus = header.responseStatus,
                status = header.status,
                transactionId = header.transactionId,
                retrieveStatus = header.retrieveStatus,
                retrieveText = header.retrieveText,
                retrieveTextCharset = header.retrieveTextCharset,
                readStatus = header.readStatus,
                contentClass = header.contentClass,
                responseText = header.responseText,
                deliveryTime = header.deliveryTime,
                deliveryReport = header.deliveryReport,
                locked = header.locked,
                subId = header.subId,
                textOnly = header.textOnly,
                creator = header.creator,
            )
    }
}

/**
 * Snapshot of `content://mms/<id>/addr` preserving sender and all group MMS participants.
 */
@Entity(
    tableName = "archived_mms_addr",
    foreignKeys = [
        ForeignKey(
            entity = ArchivedMmsPduEntity::class,
            parentColumns = ["message_meta_id"],
            childColumns = ["message_meta_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["message_meta_id", "seq_order"])],
)
data class ArchivedMmsAddrEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "archived_addr_id")
    val archivedAddrId: Long = 0L,
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "seq_order")
    val seqOrder: Int,
    @ColumnInfo(name = "address")
    val address: String,
    @ColumnInfo(name = "addr_type")
    val addrType: Int,
    @ColumnInfo(name = "charset")
    val charset: Int,
) {
    fun toDomainAddr(): MmsAddressEntry =
        MmsAddressEntry(
            seqOrder = seqOrder,
            address = address,
            addrType = addrType,
            charset = charset,
        )
}

/**
 * Snapshot of `content://mms/<id>/part` preserving SMIL XML layout, text parts, and Tink
 * `StreamingAead` ciphertext pointers + SHA-256 digests for binary `_data` attachments.
 */
@Entity(
    tableName = "archived_mms_part",
    foreignKeys = [
        ForeignKey(
            entity = ArchivedMmsPduEntity::class,
            parentColumns = ["message_meta_id"],
            childColumns = ["message_meta_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["message_meta_id", "seq_order"])],
)
data class ArchivedMmsPartEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "archived_part_id")
    val archivedPartId: Long = 0L,
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "seq_order")
    val seqOrder: Int,
    @ColumnInfo(name = "seq")
    val seq: Int,
    @ColumnInfo(name = "ct")
    val contentType: String,
    @ColumnInfo(name = "name")
    val name: String?,
    @ColumnInfo(name = "chset")
    val charset: Int?,
    @ColumnInfo(name = "cd")
    val contentDisposition: String?,
    @ColumnInfo(name = "fn")
    val fileName: String?,
    @ColumnInfo(name = "cid")
    val contentId: String?,
    @ColumnInfo(name = "cl")
    val contentLocation: String?,
    @ColumnInfo(name = "ctt_t")
    val contentTransferEncoding: String?,
    @ColumnInfo(name = "text_content")
    val textContent: String?,
    @ColumnInfo(name = "original_part_id")
    val originalPartId: Long?,
    @ColumnInfo(name = "encrypted_file_relative_path")
    val encryptedFileRelativePath: String?,
    @ColumnInfo(name = "plaintext_sha256")
    val plaintextSha256: String?,
    @ColumnInfo(name = "ciphertext_sha256")
    val ciphertextSha256: String?,
    @ColumnInfo(name = "plaintext_byte_size")
    val plaintextByteSize: Long?,
    @ColumnInfo(name = "associated_data")
    val associatedData: String?,
) {
    fun toDomainPart(): MmsPartEntry =
        MmsPartEntry(
            seqOrder = seqOrder,
            seq = seq,
            contentType = contentType,
            name = name,
            charset = charset,
            contentDisposition = contentDisposition,
            fileName = fileName,
            contentId = contentId,
            contentLocation = contentLocation,
            contentTransferEncoding = contentTransferEncoding,
            textContent = textContent,
            originalPartId = originalPartId,
            encryptedAttachment =
                if (
                    encryptedFileRelativePath != null &&
                    plaintextSha256 != null &&
                    ciphertextSha256 != null &&
                    plaintextByteSize != null &&
                    associatedData != null
                ) {
                    EncryptedAttachmentMetadata(
                        relativeFilePath = encryptedFileRelativePath,
                        plaintextSha256 = plaintextSha256,
                        ciphertextSha256 = ciphertextSha256,
                        plaintextByteSize = plaintextByteSize,
                        associatedData = associatedData,
                    )
                } else {
                    null
                },
        )
}

/**
 * Suppression tombstone written inside SQLCipher *before* deleting rows from `TelephonyProvider`.
 *
 * Prevents `ContentObserver` and periodic `TelephonyProvider` reconciliation from pruning
 * `VAULT_OWNED` or `TRASH_OWNED` messages when the provider delete notification fires.
 */
@Entity(
    tableName = "suppression_tombstone",
    foreignKeys = [
        ForeignKey(
            entity = MessageMetaEntity::class,
            parentColumns = ["message_meta_id"],
            childColumns = ["message_meta_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["message_meta_id"], unique = true),
        Index(value = ["protocol", "suppressed_provider_id"]),
        Index(value = ["ownership_state", "protocol", "suppressed_provider_id"]),
        Index(value = ["suppressed_provider_uri"]),
        Index(value = ["envelope_fingerprint"]),
    ],
)
data class SuppressionTombstoneEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "tombstone_id")
    val tombstoneId: Long = 0L,
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "protocol")
    val protocol: MessageProtocol,
    @ColumnInfo(name = "suppressed_provider_id")
    val suppressedProviderId: Long,
    @ColumnInfo(name = "suppressed_provider_uri")
    val suppressedProviderUri: String,
    @ColumnInfo(name = "envelope_fingerprint")
    val envelopeFingerprint: String,
    @ColumnInfo(name = "ownership_state")
    val ownershipState: MessageStorageState,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long,
)

/**
 * Tracks threads marked as Private Conversations so incoming messages on locked threads
 * are routed directly to `VAULT_OWNED` and suppressed from notifications.
 */
@Entity(
    tableName = "vaulted_thread_rule",
    indices = [Index(value = ["normalized_address_key"])],
)
data class VaultedThreadEntity(
    @PrimaryKey
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "normalized_address_key")
    val normalizedAddressKey: String,
    @ColumnInfo(name = "locked_at_millis")
    val lockedAtMillis: Long,
)

/**
 * FTS4 search index populated strictly for `PROVIDER_BACKED` messages (`SPEC.md` Section 4.10 & 5.3).
 * Any transition to `VAULT_OWNED` or `TRASH_OWNED` atomically deletes the `rowid` from FTS.
 */
@Fts4
@Entity(tableName = "message_search_fts")
data class MessageSearchFtsEntity(
    @PrimaryKey
    @ColumnInfo(name = "rowid")
    val rowId: Long,
    @ColumnInfo(name = "sender_address")
    val senderAddress: String,
    @ColumnInfo(name = "display_title")
    val displayTitle: String,
    @ColumnInfo(name = "searchable_body")
    val searchableBody: String,
)

fun buildMmsDomainEnvelope(
    pdu: ArchivedMmsPduEntity,
    addrs: List<ArchivedMmsAddrEntity>,
    parts: List<ArchivedMmsPartEntity>,
): MmsEnvelope =
    MmsEnvelope(
        pdu = pdu.toDomainHeader(),
        addresses = addrs.sortedBy { it.seqOrder }.map { it.toDomainAddr() },
        parts = parts.sortedBy { it.seqOrder }.map { it.toDomainPart() },
    )
