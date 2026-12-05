package com.mysmsapp.privatesms.core.model

/**
 * Complete snapshot of an Android `Telephony.Sms` row so restoration into `TelephonyProvider`
 * preserves sender, timestamps, box type, read/seen state, SIM subscription, and service center.
 */
data class SmsEnvelope(
    val originalProviderId: Long,
    val originalThreadId: Long,
    val address: String,
    val body: String,
    val dateMillis: Long,
    val dateSentMillis: Long,
    val smsType: Int,
    val read: Boolean,
    val seen: Boolean,
    val status: Int = -1,
    val subject: String? = null,
    val serviceCenter: String? = null,
    val protocolId: Int? = null,
    val replyPathPresent: Boolean = false,
    val locked: Boolean = false,
    val subId: Int = -1,
    val errorCode: Int = 0,
    val creator: String? = null,
    val person: Int? = null,
)

/**
 * Complete snapshot of an Android `Telephony.Mms` (`pdu`), `addr`, and `part` hierarchy,
 * including SMIL presentation layout, group MMS addresses, and encrypted media metadata.
 */
data class MmsEnvelope(
    val pdu: MmsPduHeader,
    val addresses: List<MmsAddressEntry>,
    val parts: List<MmsPartEntry>,
) {
    init {
        require(addresses.isNotEmpty()) { "MMS envelope must preserve at least one addr row." }
    }
}

data class MmsPduHeader(
    val originalPduId: Long,
    val originalThreadId: Long,
    val msgBox: Int,
    val dateSeconds: Long,
    val dateSentSeconds: Long,
    val read: Boolean,
    val seen: Boolean,
    val messageIdHeader: String? = null,
    val subject: String? = null,
    val subjectCharset: Int? = 106, // UTF-8 MIBenum
    val contentType: String = "application/vnd.wap.multipart.related",
    val contentLocation: String? = null,
    val expiry: Long? = null,
    val messageClass: String? = "personal",
    val pduMessageType: Int = 132, // PduHeaders.MESSAGE_TYPE_RETRIEVE_CONF
    val mmsVersion: Int = 18, // PduHeaders.MMS_VERSION_1_2 (0x12)
    val messageSize: Long? = null,
    val priority: Int = 129, // PduHeaders.PRIORITY_NORMAL
    val readReport: Int? = null,
    val reportAllowed: Int? = null,
    val responseStatus: Int? = null,
    val status: Int? = null,
    val transactionId: String? = null,
    val retrieveStatus: Int? = null,
    val retrieveText: String? = null,
    val retrieveTextCharset: Int? = null,
    val readStatus: Int? = null,
    val contentClass: Int? = null,
    val responseText: String? = null,
    val deliveryTime: Long? = null,
    val deliveryReport: Int? = null,
    val locked: Boolean = false,
    val subId: Int = -1,
    val textOnly: Boolean = false,
    val creator: String? = null,
)

/**
 * Represents a row in `content://mms/<id>/addr`.
 * Common `addrType` values from AOSP `PduHeaders`:
 * - `137` = FROM
 * - `151` = TO
 * - `130` = CC
 * - `129` = BCC
 */
data class MmsAddressEntry(
    val seqOrder: Int,
    val address: String,
    val addrType: Int,
    val charset: Int = 106,
) {
    companion object {
        const val PDU_HEADER_BCC = 129
        const val PDU_HEADER_CC = 130
        const val PDU_HEADER_FROM = 137
        const val PDU_HEADER_TO = 151
    }
}

/**
 * Represents a row in `content://mms/<id>/part` (SMIL layout, plain text, or binary `_data` media).
 */
data class MmsPartEntry(
    val seqOrder: Int,
    val seq: Int,
    val contentType: String,
    val name: String? = null,
    val charset: Int? = null,
    val contentDisposition: String? = null,
    val fileName: String? = null,
    val contentId: String? = null,
    val contentLocation: String? = null,
    val contentTransferEncoding: String? = null,
    val textContent: String? = null,
    val originalPartId: Long? = null,
    val encryptedAttachment: EncryptedAttachmentMetadata? = null,
) {
    val isSmilPart: Boolean
        get() = contentType.equals("application/smil", ignoreCase = true)

    val isBinaryMediaPart: Boolean
        get() = encryptedAttachment != null

    val isImageMediaPart: Boolean
        get() = contentType.startsWith("image/", ignoreCase = true)
}

data class EncryptedAttachmentMetadata(
    val relativeFilePath: String,
    val plaintextSha256: String,
    val ciphertextSha256: String,
    val plaintextByteSize: Long,
    val associatedData: String,
)
