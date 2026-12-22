package com.mysmsapp.privatesms.feature.backup.restore

import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.model.ArchivedMmsPartRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import java.security.MessageDigest

internal data class VaultTrashMmsDedupInput(
    val storageState: MessageStorageState,
    val address: String,
    val timestampMillis: Long,
    val msgBox: Int,
    val messageIdHeader: String?,
    val partDigests: List<String>,
)

internal fun parseHiddenStorageState(raw: String?): MessageStorageState? =
    when (raw?.trim()?.uppercase()) {
        MessageStorageState.VAULT_OWNED.name -> MessageStorageState.VAULT_OWNED
        MessageStorageState.TRASH_OWNED.name -> MessageStorageState.TRASH_OWNED
        else -> null
    }

internal fun parseOriginStorageState(raw: String?): MessageStorageState? =
    raw?.trim()?.uppercase()?.let { name ->
        MessageStorageState.entries.firstOrNull { it.name == name }
    }

internal fun buildVaultTrashSmsDedupKey(
    storageState: MessageStorageState,
    address: String,
    dateMillis: Long,
    smsType: Int,
    bodyText: String,
): String {
    val normAddr = SenderAddressNormalizer().normalize(address)
    val bodyHash = sha256Hex(bodyText.encodeToByteArray())
    return "vt-sms:${storageState.name}|$normAddr|$dateMillis|$smsType|$bodyHash"
}

internal fun buildVaultTrashMmsDedupKey(input: VaultTrashMmsDedupInput): String {
    val normAddr = SenderAddressNormalizer().normalize(input.address)
    val partsJoined = input.partDigests.sorted().joinToString(",")
    return "vt-mms:${input.storageState.name}|$normAddr|${input.timestampMillis}|" +
        "${input.msgBox}|${input.messageIdHeader.orEmpty()}|$partsJoined"
}

internal fun VaultTrashSmsRecord.toEntities(storageState: MessageStorageState): Pair<MessageMetaEntity, ArchivedSmsEnvelopeEntity> {
    val meta =
        MessageMetaEntity(
            messageMetaId = 0L,
            threadId = threadId,
            address = address,
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = storageState,
            originBeforeTrash = parseOriginStorageState(originBeforeTrash),
            timestampMillis = timestampMillis,
            isRead = isRead,
            displayTitle = displayTitle,
            previewSummary = previewSummary,
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = trashedAtMillis,
            purgeEligibleAtMillis = purgeEligibleAtMillis,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis,
            subscriptionId = subscriptionId,
            simSlot = simSlot,
            normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(address),
        )
    val envelope =
        ArchivedSmsEnvelopeEntity(
            messageMetaId = 0L,
            originalProviderId = originalProviderId,
            originalThreadId = originalThreadId,
            address = address,
            body = body,
            dateMillis = dateMillis,
            dateSentMillis = dateSentMillis,
            smsType = smsType,
            read = isRead,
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
    return meta to envelope
}

internal fun VaultTrashMmsRecord.toMetaAndPduEntities(storageState: MessageStorageState): Pair<MessageMetaEntity, ArchivedMmsPduEntity> {
    val meta =
        MessageMetaEntity(
            messageMetaId = 0L,
            threadId = threadId,
            address = address,
            protocol = MessageProtocol.MMS,
            providerMessageId = null,
            storageState = storageState,
            originBeforeTrash = parseOriginStorageState(originBeforeTrash),
            timestampMillis = timestampMillis,
            isRead = isRead,
            displayTitle = displayTitle,
            previewSummary = previewSummary,
            attachmentCount = attachmentCount,
            mmsPhotoCount = mmsPhotoCount,
            trashedAtMillis = trashedAtMillis,
            purgeEligibleAtMillis = purgeEligibleAtMillis,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis,
            subscriptionId = subscriptionId,
            simSlot = simSlot,
            normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(address),
        )
    return meta to pdu.toArchivedPduEntity()
}

internal fun ArchivedMmsPduRecord.toArchivedPduEntity(): ArchivedMmsPduEntity =
    ArchivedMmsPduEntity(
        messageMetaId = 0L,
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

internal fun ArchivedMmsPartRecord.toArchivedPartEntity(encrypted: EncryptedAttachmentMetadata?): ArchivedMmsPartEntity =
    ArchivedMmsPartEntity(
        archivedPartId = 0L,
        messageMetaId = 0L,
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
        encryptedFileRelativePath = encrypted?.relativeFilePath,
        plaintextSha256 = encrypted?.plaintextSha256 ?: blobSha256,
        ciphertextSha256 = encrypted?.ciphertextSha256,
        plaintextByteSize = encrypted?.plaintextByteSize ?: plaintextByteSize,
        associatedData = encrypted?.associatedData ?: associatedData,
    )

internal fun VaultTrashMmsRecord.toArchivedAddrEntities(): List<ArchivedMmsAddrEntity> =
    addresses.map { addr ->
        ArchivedMmsAddrEntity(
            archivedAddrId = 0L,
            messageMetaId = 0L,
            seqOrder = addr.seqOrder,
            address = addr.address,
            addrType = addr.addrType,
            charset = addr.charset,
        )
    }

private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
