package com.mysmsapp.privatesms.core.telephony.custody

import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsCharset
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageClass
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageType
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPart
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPriority
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsVersion
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SmilDocumentBuilder
import com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID

/**
 * Pure helper utilities for Private Vault outbound MMS custody:
 * - Builds clean-room WAP-209 `SendReqPdu` frames for single-recipient vault replies.
 * - Encrypts binary MMS parts via [TinkStreamingAttachmentCrypto] before SQLCipher persistence
 *   and cleans up orphaned ciphertext files if database insertion fails.
 * - Reconstructs & verifies encrypted parts on retry without touching `Telephony.Mms`.
 */
internal object VaultOutboundMmsCustodyHelper {
    private const val VAULT_PREVIEW_MAX_CHARS = 160
    private const val TX_ID_HEX_LENGTH = 16

    fun newTransactionId(): String = "vtx-${UUID.randomUUID().toString().replace("-", "").take(TX_ID_HEX_LENGTH)}"

    @Suppress("LongParameterList")
    fun buildSendReq(
        recipient: String,
        textBody: String?,
        preparedAttachments: List<MmsAttachmentInput>,
        carrierConfig: MmsCarrierConfig,
        requestedDeliveryReport: Boolean,
        transactionId: String,
        timestampEpochMs: Long,
    ): SendReqPdu {
        val parts =
            SmilDocumentBuilder.assembleMultipartRelatedParts(
                textBody = textBody,
                textCharsetMibEnum = MmsCharset.MIB_UTF_8,
                attachments = preparedAttachments,
            )
        return SendReqPdu(
            transactionId = transactionId,
            dateEpochSeconds = EpochMillis(timestampEpochMs).toMmsProviderSeconds(),
            from = null, // Emit WAP-209 Insert-address-token (0x81) so carrier MMSC stamps SIM MSISDN
            to = listOf(MmsAddress(recipient)),
            cc = emptyList(),
            bcc = emptyList(),
            subject = null,
            deliveryReport = requestedDeliveryReport || carrierConfig.deliveryReportsEnabled,
            readReport = carrierConfig.readReportsEnabled,
            parts = parts,
        )
    }

    fun buildVaultMmsPreview(
        textBody: String?,
        attachments: List<MmsAttachmentInput>,
    ): String {
        val trimmedText = textBody?.trim().orEmpty()
        if (trimmedText.isNotEmpty()) {
            return trimmedText.take(VAULT_PREVIEW_MAX_CHARS)
        }
        val first = attachments.firstOrNull() ?: return "Attachment"
        val ct = first.contentType.lowercase()
        val label =
            when {
                ct.startsWith("image/") -> "Photo"
                ct.startsWith("video/") -> "Video"
                ct.startsWith("audio/") -> "Audio"
                ct.contains("vcard") -> "Contact"
                ct == "application/pdf" -> "PDF"
                else -> "Attachment"
            }
        return if (attachments.size > 1) {
            "$label (+${attachments.size - 1})"
        } else {
            label
        }
    }

    @Suppress("LongMethod", "LongParameterList", "TooGenericExceptionCaught")
    suspend fun encryptAndPersistOutboundMms(
        vaultDao: VaultTrashDao,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        creatorPackageName: String,
        threadId: Long,
        recipient: String,
        normalizedAddress: String,
        displayTitle: String,
        preview: String,
        sendReq: SendReqPdu,
        encodedSizeBytes: Int,
        subId: Int,
        simSlot: Int?,
        timestampEpochMs: Long,
        textOnly: Boolean,
        preRegisteredContactsStore: VaultPreRegisteredContactsStore? = null,
    ): Long {
        val encryptedPaths = mutableListOf<String>()
        try {
            val partEntities =
                sendReq.parts.mapIndexed { index, part ->
                    val isInlineText =
                        part.contentType.equals(WspContentTypeCodec.MIME_SMIL, ignoreCase = true) ||
                            part.contentType.equals("text/plain", ignoreCase = true)
                    if (isInlineText) {
                        val decodedText =
                            MmsCharset.decodeText(
                                rawBytes = part.payload,
                                mibEnum = part.charsetMibEnum ?: MmsCharset.MIB_UTF_8,
                            )
                        ArchivedMmsPartEntity(
                            messageMetaId = 0L,
                            seqOrder = index,
                            seq = index,
                            contentType = part.contentType,
                            name = part.name,
                            charset = part.charsetMibEnum ?: MmsCharset.MIB_UTF_8,
                            contentDisposition = null,
                            fileName = part.filename,
                            contentId = part.contentId,
                            contentLocation = part.contentLocation,
                            contentTransferEncoding = null,
                            textContent = decodedText,
                            originalPartId = null,
                            encryptedFileRelativePath = null,
                            plaintextSha256 = null,
                            ciphertextSha256 = null,
                            plaintextByteSize = null,
                            associatedData = null,
                        )
                    } else {
                        val aad = "vault-mms:${sendReq.transactionId}:part:$index:${part.contentType}"
                        val encrypted =
                            attachmentCrypto.encryptAndVerifyAttachment(
                                plaintextSource = ByteArrayInputStream(part.payload),
                                associatedData = aad,
                                subdirectory = TinkStreamingAttachmentCrypto.VAULT_ATTACHMENTS_DIR_NAME,
                            )
                        encryptedPaths += encrypted.relativeFilePath
                        ArchivedMmsPartEntity(
                            messageMetaId = 0L,
                            seqOrder = index,
                            seq = index,
                            contentType = part.contentType,
                            name = part.name,
                            charset = part.charsetMibEnum,
                            contentDisposition = null,
                            fileName = part.filename,
                            contentId = part.contentId,
                            contentLocation = part.contentLocation,
                            contentTransferEncoding = null,
                            textContent = null,
                            originalPartId = null,
                            encryptedFileRelativePath = encrypted.relativeFilePath,
                            plaintextSha256 = encrypted.plaintextSha256,
                            ciphertextSha256 = encrypted.ciphertextSha256,
                            plaintextByteSize = encrypted.plaintextByteSize,
                            associatedData = encrypted.associatedData,
                        )
                    }
                }

            val dateSeconds = EpochMillis(timestampEpochMs).toMmsProviderSeconds()
            val binaryParts = partEntities.filter { it.encryptedFileRelativePath != null }
            val attachmentCount = binaryParts.size
            val mmsPhotoCount =
                binaryParts.count { part ->
                    part.contentType.lowercase(Locale.ROOT).startsWith("image/")
                }
            val meta =
                MessageMetaEntity(
                    threadId = threadId,
                    address = recipient,
                    protocol = MessageProtocol.MMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = timestampEpochMs,
                    isRead = true,
                    displayTitle = displayTitle,
                    previewSummary = preview,
                    attachmentCount = attachmentCount,
                    mmsPhotoCount = mmsPhotoCount,
                    createdAtMillis = timestampEpochMs,
                    updatedAtMillis = timestampEpochMs,
                    subscriptionId = subId.takeIf { it >= 0 },
                    simSlot = simSlot,
                    normalizedAddress = normalizedAddress,
                    isOutbound = true,
                )
            val pdu =
                ArchivedMmsPduEntity(
                    messageMetaId = 0L,
                    originalPduId = 0L,
                    originalThreadId = threadId,
                    msgBox = Telephony.Mms.MESSAGE_BOX_OUTBOX,
                    dateSeconds = dateSeconds,
                    dateSentSeconds = dateSeconds,
                    read = true,
                    seen = true,
                    messageIdHeader = null,
                    subject = sendReq.subject?.text,
                    subjectCharset = sendReq.subject?.charsetMibEnum,
                    contentType = WspContentTypeCodec.MIME_MULTIPART_RELATED,
                    contentLocation = null,
                    expiry = null,
                    messageClass = MmsMessageClass.PERSONAL.tokenName,
                    pduMessageType = MmsMessageType.SEND_REQ.wireOctet,
                    mmsVersion = MmsVersion.V1_2.wireOctet,
                    messageSize = encodedSizeBytes.toLong(),
                    priority = MmsPriority.NORMAL.wireOctet,
                    readReport = if (sendReq.readReport) Wap209Headers.BOOL_YES else Wap209Headers.BOOL_NO,
                    reportAllowed = null,
                    responseStatus = null,
                    status = null,
                    transactionId = sendReq.transactionId,
                    retrieveStatus = null,
                    retrieveText = null,
                    retrieveTextCharset = null,
                    readStatus = null,
                    contentClass = null,
                    responseText = null,
                    deliveryTime = null,
                    deliveryReport = if (sendReq.deliveryReport) Wap209Headers.BOOL_YES else Wap209Headers.BOOL_NO,
                    locked = false,
                    subId = subId,
                    textOnly = textOnly,
                    creator = creatorPackageName,
                )
            val addrs =
                listOf(
                    ArchivedMmsAddrEntity(
                        messageMetaId = 0L,
                        seqOrder = 0,
                        address = recipient,
                        addrType = Wap209Headers.TO,
                        charset = MmsCharset.MIB_UTF_8,
                    ),
                )
            val vaultedThread =
                if (threadId > 0L) {
                    VaultedThreadEntity(
                        threadId = threadId,
                        normalizedAddressKey = normalizedAddress,
                        lockedAtMillis = timestampEpochMs,
                    )
                } else {
                    null
                }

            val insertedMetaId =
                vaultDao.insertVaultOutboundMmsAtomic(
                    meta = meta,
                    pdu = pdu,
                    addrs = addrs,
                    parts = partEntities,
                    vaultedThread = vaultedThread,
                )
            if (threadId <= 0L && preRegisteredContactsStore != null) {
                preRegisteredContactsStore.registerContact(
                    rawAddress = recipient,
                    displayName = displayTitle.takeIf { it.isNotBlank() && it != recipient },
                    nowMillis = timestampEpochMs,
                )
            }
            return insertedMetaId
        } catch (ce: CancellationException) {
            cleanupEncryptedPaths(attachmentCrypto, encryptedPaths)
            throw ce
        } catch (t: Throwable) {
            cleanupEncryptedPaths(attachmentCrypto, encryptedPaths)
            throw t
        }
    }

    private fun cleanupEncryptedPaths(
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        encryptedPaths: List<String>,
    ) {
        encryptedPaths.forEach { path ->
            runCatching { attachmentCrypto.deleteCiphertextAttachment(path) }
        }
    }

    @Suppress("LongParameterList")
    fun reconstructRetrySendReq(
        pdu: ArchivedMmsPduEntity,
        addrs: List<ArchivedMmsAddrEntity>,
        parts: List<ArchivedMmsPartEntity>,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        carrierConfig: MmsCarrierConfig,
        requestedDeliveryReport: Boolean,
        transactionId: String,
        timestampEpochMs: Long,
    ): SendReqPdu? {
        val toList =
            addrs
                .filter { it.addrType == Wap209Headers.TO }
                .mapNotNull { entry ->
                    entry.address.trim().takeIf { it.isNotEmpty() }?.let { trimmed ->
                        MmsAddress(address = trimmed, charsetMibEnum = entry.charset)
                    }
                }
        if (toList.isEmpty()) return null

        val reconstructedParts =
            parts
                .sortedWith(
                    compareBy<ArchivedMmsPartEntity> { part ->
                        if (part.contentType.equals(WspContentTypeCodec.MIME_SMIL, ignoreCase = true)) 0 else 1
                    }.thenBy { it.seqOrder },
                ).mapNotNull { part -> reconstructRetryPart(part, attachmentCrypto) }
        if (reconstructedParts.isEmpty()) return null

        return SendReqPdu(
            transactionId = transactionId,
            dateEpochSeconds = EpochMillis(timestampEpochMs).toMmsProviderSeconds(),
            from = null,
            to = toList,
            cc = emptyList(),
            bcc = emptyList(),
            subject =
                pdu.subject?.takeIf { it.isNotBlank() }?.let {
                    com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText(
                        it,
                        pdu.subjectCharset ?: MmsCharset.MIB_UTF_8,
                    )
                },
            deliveryReport = requestedDeliveryReport || carrierConfig.deliveryReportsEnabled,
            readReport = carrierConfig.readReportsEnabled,
            parts = reconstructedParts,
        )
    }

    private fun reconstructRetryPart(
        part: ArchivedMmsPartEntity,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
    ): MmsPart? {
        val encryptedPath = part.encryptedFileRelativePath
        val payload =
            if (!encryptedPath.isNullOrBlank()) {
                val metadata =
                    EncryptedAttachmentMetadata(
                        relativeFilePath = encryptedPath,
                        plaintextSha256 = part.plaintextSha256 ?: return null,
                        ciphertextSha256 = part.ciphertextSha256 ?: return null,
                        plaintextByteSize = part.plaintextByteSize ?: return null,
                        associatedData = part.associatedData ?: return null,
                    )
                val baos = ByteArrayOutputStream()
                attachmentCrypto.decryptAndVerifyAttachment(metadata, baos)
                baos.toByteArray()
            } else {
                part.textContent?.let { text ->
                    MmsCharset.encodeText(text, part.charset ?: MmsCharset.MIB_UTF_8)
                } ?: return null
            }
        return MmsPart(
            contentType = part.contentType,
            payload = payload,
            contentId = part.contentId,
            contentLocation = part.contentLocation,
            name = part.name,
            filename = part.fileName,
            charsetMibEnum = part.charset,
        )
    }
}
