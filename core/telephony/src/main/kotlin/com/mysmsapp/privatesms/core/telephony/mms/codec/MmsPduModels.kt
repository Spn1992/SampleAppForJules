package com.mysmsapp.privatesms.core.telephony.mms.codec

/**
 * Clean-room protocol constants and immutable models derived from OMA MMS Encapsulation
 * (`OMA-TS-MMS_ENC-V1_3` / `WAP-209-MMSEncapsulation`).
 */
object Wap209Headers {
    const val BCC: Int = 0x81
    const val CC: Int = 0x82
    const val CONTENT_LOCATION: Int = 0x83
    const val CONTENT_TYPE: Int = 0x84
    const val DATE: Int = 0x85
    const val DELIVERY_REPORT: Int = 0x86
    const val DELIVERY_TIME: Int = 0x87
    const val EXPIRY: Int = 0x88
    const val FROM: Int = 0x89
    const val MESSAGE_CLASS: Int = 0x8A
    const val MESSAGE_ID: Int = 0x8B
    const val MESSAGE_TYPE: Int = 0x8C
    const val MMS_VERSION: Int = 0x8D
    const val MESSAGE_SIZE: Int = 0x8E
    const val PRIORITY: Int = 0x8F
    const val READ_REPORT: Int = 0x90
    const val REPORT_ALLOWED: Int = 0x91
    const val RESPONSE_STATUS: Int = 0x92
    const val RESPONSE_TEXT: Int = 0x93
    const val SENDER_VISIBILITY: Int = 0x94
    const val STATUS: Int = 0x95
    const val SUBJECT: Int = 0x96
    const val TO: Int = 0x97
    const val TRANSACTION_ID: Int = 0x98
    const val RETRIEVE_STATUS: Int = 0x99
    const val RETRIEVE_TEXT: Int = 0x9A
    const val READ_STATUS: Int = 0x9B

    const val TOKEN_ADDRESS_PRESENT: Int = 0x80
    const val TOKEN_INSERT_ADDRESS: Int = 0x81

    const val TOKEN_ABSOLUTE_TIME: Int = 0x80
    const val TOKEN_RELATIVE_TIME: Int = 0x81

    const val BOOL_YES: Int = 0x80
    const val BOOL_NO: Int = 0x81
}

enum class MmsMessageType(
    val wireOctet: Int,
) {
    SEND_REQ(0x80),
    SEND_CONF(0x81),
    NOTIFICATION_IND(0x82),
    NOTIFY_RESP_IND(0x83),
    RETRIEVE_CONF(0x84),
    ACKNOWLEDGE_IND(0x85),
    DELIVERY_IND(0x86),
    ;

    companion object {
        fun fromWireOctet(octet: Int): MmsMessageType? = entries.firstOrNull { it.wireOctet == octet }
    }
}

enum class MmsVersion(
    val major: Int,
    val minor: Int,
    val wireOctet: Int,
) {
    V1_0(1, 0, 0x90),
    V1_1(1, 1, 0x91),
    V1_2(1, 2, 0x92),
    V1_3(1, 3, 0x93),
    ;

    val shortIntValue: Int
        get() = wireOctet and 0x7F

    companion object {
        fun fromWireOctet(octet: Int): MmsVersion = entries.firstOrNull { it.wireOctet == octet } ?: V1_2
    }
}

enum class MmsMessageClass(
    val wireOctet: Int,
    val tokenName: String,
) {
    PERSONAL(0x80, "personal"),
    ADVERTISEMENT(0x81, "advertisement"),
    INFORMATIONAL(0x82, "informational"),
    AUTO(0x83, "auto"),
    ;

    companion object {
        fun fromWireOctet(octet: Int): MmsMessageClass = entries.firstOrNull { it.wireOctet == octet } ?: PERSONAL

        fun fromToken(token: String): MmsMessageClass =
            entries.firstOrNull { it.tokenName.equals(token.trim(), ignoreCase = true) } ?: PERSONAL
    }
}

enum class MmsPriority(
    val wireOctet: Int,
) {
    LOW(0x80),
    NORMAL(0x81),
    HIGH(0x82),
    ;

    companion object {
        fun fromWireOctet(octet: Int): MmsPriority = entries.firstOrNull { it.wireOctet == octet } ?: NORMAL
    }
}

enum class MmsDeliveryStatus(
    val wireOctet: Int,
) {
    EXPIRED(0x80),
    RETRIEVED(0x81),
    REJECTED(0x82),
    DEFERRED(0x83),
    UNRECOGNISED(0x84),
    INDETERMINATE(0x85),
    FORWARDED(0x86),
    UNREACHABLE(0x87),
    ;

    companion object {
        fun fromWireOctet(octet: Int): MmsDeliveryStatus = entries.firstOrNull { it.wireOctet == octet } ?: INDETERMINATE
    }
}

enum class MmsResponseStatus(
    val wireOctet: Int,
    val isSuccess: Boolean,
    val isTransientFailure: Boolean,
) {
    OK(0x80, isSuccess = true, isTransientFailure = false),
    ERR_UNSPECIFIED(0x81, isSuccess = false, isTransientFailure = false),
    ERR_SERVICE_DENIED(0x82, isSuccess = false, isTransientFailure = false),
    ERR_MESSAGE_FORMAT_CORRUPT(0x83, isSuccess = false, isTransientFailure = false),
    ERR_SENDING_ADDRESS_UNRESOLVED(0x84, isSuccess = false, isTransientFailure = false),
    ERR_MESSAGE_NOT_FOUND(0x85, isSuccess = false, isTransientFailure = false),
    ERR_NETWORK_PROBLEM(0x86, isSuccess = false, isTransientFailure = true),
    ERR_CONTENT_NOT_ACCEPTED(0x87, isSuccess = false, isTransientFailure = false),
    ERR_UNSUPPORTED_MESSAGE(0x88, isSuccess = false, isTransientFailure = false),
    ERR_TRANSIENT_FAILURE(0xC0, isSuccess = false, isTransientFailure = true),
    ERR_TRANSIENT_SENDING_ADDRESS_UNRESOLVED(0xC1, isSuccess = false, isTransientFailure = true),
    ERR_TRANSIENT_MESSAGE_NOT_FOUND(0xC2, isSuccess = false, isTransientFailure = true),
    ERR_TRANSIENT_NETWORK_PROBLEM(0xC3, isSuccess = false, isTransientFailure = true),
    ERR_PERMANENT_FAILURE(0xE0, isSuccess = false, isTransientFailure = false),
    ERR_PERMANENT_SERVICE_DENIED(0xE1, isSuccess = false, isTransientFailure = false),
    ERR_PERMANENT_MESSAGE_FORMAT_CORRUPT(0xE2, isSuccess = false, isTransientFailure = false),
    ERR_PERMANENT_SENDING_ADDRESS_UNRESOLVED(0xE3, isSuccess = false, isTransientFailure = false),
    ERR_PERMANENT_CONTENT_NOT_ACCEPTED(0xE5, isSuccess = false, isTransientFailure = false),
    UNKNOWN_ERROR(0xFF, isSuccess = false, isTransientFailure = false),
    ;

    companion object {
        fun fromWireOctet(octet: Int): MmsResponseStatus =
            entries.firstOrNull { it.wireOctet == octet }
                ?: if (octet in 0xC0..0xDF) ERR_TRANSIENT_FAILURE else UNKNOWN_ERROR
    }
}

enum class MmsRetrieveStatus(
    val wireOctet: Int,
    val isSuccess: Boolean,
    val isTransientFailure: Boolean,
) {
    OK(0x80, isSuccess = true, isTransientFailure = false),
    ERR_TRANSIENT_FAILURE(0xC0, isSuccess = false, isTransientFailure = true),
    ERR_TRANSIENT_MESSAGE_NOT_FOUND(0xC1, isSuccess = false, isTransientFailure = true),
    ERR_TRANSIENT_NETWORK_PROBLEM(0xC2, isSuccess = false, isTransientFailure = true),
    ERR_PERMANENT_FAILURE(0xE0, isSuccess = false, isTransientFailure = false),
    ERR_PERMANENT_SERVICE_DENIED(0xE1, isSuccess = false, isTransientFailure = false),
    ERR_PERMANENT_MESSAGE_NOT_FOUND(0xE2, isSuccess = false, isTransientFailure = false),
    ERR_PERMANENT_CONTENT_UNSUPPORTED(0xE3, isSuccess = false, isTransientFailure = false),
    UNKNOWN_ERROR(0xFF, isSuccess = false, isTransientFailure = false),
    ;

    companion object {
        fun fromWireOctet(octet: Int): MmsRetrieveStatus =
            entries.firstOrNull { it.wireOctet == octet }
                ?: if (octet in 0xC0..0xDF) ERR_TRANSIENT_FAILURE else UNKNOWN_ERROR
    }
}

enum class MmsAddressType(
    val suffix: String,
) {
    PLMN("/TYPE=PLMN"),
    IPV4("/TYPE=IPv4"),
    IPV6("/TYPE=IPv6"),
    EMAIL(""),
    ALPHANUMERIC(""),
}

/**
 * Clean-room representation of an MMS address (`WAP-209` Section 8), stripping `/TYPE=PLMN`
 * for application & `Telephony.Mms.Addr` storage while re-attaching `/TYPE=PLMN` on the wire.
 */
data class MmsAddress(
    val address: String,
    val type: MmsAddressType = inferType(address),
    val charsetMibEnum: Int = MmsCharset.MIB_UTF_8,
) {
    fun toWireEncodedText(): MmsEncodedText {
        val wireText =
            if (type.suffix.isNotEmpty() && !address.endsWith(type.suffix, ignoreCase = true)) {
                address + type.suffix
            } else {
                address
            }
        val asciiSafe = wireText.all { it.code in 0x20..0x7E }
        return MmsEncodedText(
            text = wireText,
            charsetMibEnum = if (asciiSafe) MmsCharset.MIB_US_ASCII else charsetMibEnum,
        )
    }

    companion object {
        private val PLMN_REGEX = Regex("^\\+?[0-9][0-9\\-()\\s]{2,}$")
        private val TYPE_SUFFIX_REGEX = Regex("(?i)/TYPE=(PLMN|IPv4|IPv6)$")

        fun inferType(raw: String): MmsAddressType {
            val trimmed = raw.trim()
            return when {
                trimmed.contains('@') -> MmsAddressType.EMAIL
                PLMN_REGEX.matches(trimmed) -> MmsAddressType.PLMN
                else -> MmsAddressType.ALPHANUMERIC
            }
        }

        fun fromWireEncodedText(encoded: MmsEncodedText): MmsAddress {
            val raw = encoded.text.trim()
            val match = TYPE_SUFFIX_REGEX.find(raw)
            if (match == null) {
                val compact = normalizePhoneIfPlmn(raw)
                return MmsAddress(
                    address = compact,
                    type = inferType(compact),
                    charsetMibEnum = encoded.charsetMibEnum,
                )
            }
            val token = match.groupValues[1].uppercase()
            val stripped = raw.substring(0, match.range.first).trim()
            val parsedType =
                when (token) {
                    "PLMN" -> MmsAddressType.PLMN
                    "IPV4" -> MmsAddressType.IPV4
                    "IPV6" -> MmsAddressType.IPV6
                    else -> inferType(stripped)
                }
            val normalized =
                if (parsedType == MmsAddressType.PLMN) {
                    normalizePhoneIfPlmn(stripped)
                } else {
                    stripped
                }
            return MmsAddress(
                address = normalized,
                type = parsedType,
                charsetMibEnum = encoded.charsetMibEnum,
            )
        }

        private fun normalizePhoneIfPlmn(value: String): String =
            if (PLMN_REGEX.matches(value)) {
                value.filter { it.isDigit() || it == '+' }
            } else {
                value
            }
    }
}

/**
 * Single attachment or presentation part inside a WSP `multipart.*` MMS body.
 */
data class MmsPart(
    val contentType: String,
    val payload: ByteArray,
    val contentId: String? = null,
    val contentLocation: String? = null,
    val charsetMibEnum: Int? = null,
    val name: String? = null,
    val filename: String? = null,
    val contentDisposition: String? = null,
    val carrierExtensionHeaders: Map<String, String> = emptyMap(),
) {
    /**
     * Decodes textual part content (`text/plain`, `application/smil`, `text/x-vcard`) using [charsetMibEnum].
     */
    fun decodeTextPayload(): String? {
        val lower = contentType.lowercase()
        if (!lower.startsWith("text/") && lower != WspContentTypeCodec.MIME_SMIL) {
            return null
        }
        val mib = charsetMibEnum ?: MmsCharset.MIB_UTF_8
        return MmsCharset.decodeText(payload, mib)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MmsPart) return false
        return contentType == other.contentType &&
            contentId == other.contentId &&
            contentLocation == other.contentLocation &&
            charsetMibEnum == other.charsetMibEnum &&
            name == other.name &&
            filename == other.filename &&
            contentDisposition == other.contentDisposition &&
            carrierExtensionHeaders == other.carrierExtensionHeaders &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = contentType.hashCode()
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + (contentId?.hashCode() ?: 0)
        result = 31 * result + (contentLocation?.hashCode() ?: 0)
        result = 31 * result + (charsetMibEnum ?: 0)
        result = 31 * result + (name?.hashCode() ?: 0)
        result = 31 * result + (filename?.hashCode() ?: 0)
        result = 31 * result + (contentDisposition?.hashCode() ?: 0)
        result = 31 * result + carrierExtensionHeaders.hashCode()
        return result
    }
}

/**
 * Sealed hierarchy of `WAP-209` Multimedia Messaging Service PDUs.
 */
sealed interface MmsPdu {
    val messageType: MmsMessageType
    val mmsVersion: MmsVersion
}

/**
 * `M-Send.req` (`0x80`): Outbound MMS submission from client to MMSC via `SmsManager.sendMultimediaMessage`.
 */
data class SendReqPdu(
    val transactionId: String,
    override val mmsVersion: MmsVersion = MmsVersion.V1_2,
    val dateEpochSeconds: Long? = null,
    val from: MmsAddress? = null,
    val to: List<MmsAddress>,
    val cc: List<MmsAddress> = emptyList(),
    val bcc: List<MmsAddress> = emptyList(),
    val subject: MmsEncodedText? = null,
    val messageClass: MmsMessageClass = MmsMessageClass.PERSONAL,
    val expirySeconds: Long = DEFAULT_EXPIRY_RELATIVE_SECONDS,
    val expiryIsRelative: Boolean = true,
    val priority: MmsPriority = MmsPriority.NORMAL,
    val deliveryReport: Boolean = false,
    val readReport: Boolean = false,
    val contentType: WspContentType =
        WspContentType(
            mimeType = WspContentTypeCodec.MIME_MULTIPART_RELATED,
            typeParam = WspContentTypeCodec.MIME_SMIL,
            startParam = SmilDocumentBuilder.SMIL_CONTENT_ID,
        ),
    val parts: List<MmsPart>,
) : MmsPdu {
    override val messageType: MmsMessageType = MmsMessageType.SEND_REQ

    companion object {
        const val DEFAULT_EXPIRY_RELATIVE_SECONDS: Long = 7L * 24L * 3600L // 7 days
    }
}

/**
 * `M-Send.conf` (`0x81`): MMSC response returned in `SmsManager.EXTRA_MMS_DATA` upon `Send.req` completion.
 */
data class SendConfPdu(
    val transactionId: String,
    override val mmsVersion: MmsVersion = MmsVersion.V1_2,
    val responseStatus: MmsResponseStatus,
    val messageId: String? = null,
    val responseText: MmsEncodedText? = null,
) : MmsPdu {
    override val messageType: MmsMessageType = MmsMessageType.SEND_CONF
}

/**
 * `M-Notification.ind` (`0x82`): Inbound `WAP_PUSH_DELIVER` MMS notification announcing downloadable media at [contentLocation].
 */
data class NotificationIndPdu(
    val transactionId: String,
    override val mmsVersion: MmsVersion = MmsVersion.V1_2,
    val from: MmsAddress? = null,
    val subject: MmsEncodedText? = null,
    val messageClass: MmsMessageClass = MmsMessageClass.PERSONAL,
    val messageSizeBytes: Long,
    val expirySeconds: Long,
    val expiryIsRelative: Boolean = true,
    val contentLocation: String,
    val deliveryReport: Boolean? = null,
    val carrierExtensionHeaders: Map<String, String> = emptyMap(),
    val messageId: String? = null,
    val dateEpochSeconds: Long? = null,
) : MmsPdu {
    override val messageType: MmsMessageType = MmsMessageType.NOTIFICATION_IND
}

/**
 * `M-NotifyResp.ind` (`0x83`): Client acknowledgment of `M-Notification.ind` (deferred or immediate retrieval status).
 */
data class NotifyRespIndPdu(
    val transactionId: String,
    override val mmsVersion: MmsVersion = MmsVersion.V1_2,
    val status: MmsDeliveryStatus,
    val reportAllowed: Boolean? = null,
) : MmsPdu {
    override val messageType: MmsMessageType = MmsMessageType.NOTIFY_RESP_IND
}

/**
 * `M-Retrieve.conf` (`0x84`): Downloaded inbound MMS payload written to the staged `FileProvider` URI by `SmsManager.downloadMultimediaMessage`.
 */
data class RetrieveConfPdu(
    val transactionId: String? = null,
    override val mmsVersion: MmsVersion = MmsVersion.V1_2,
    val messageId: String? = null,
    val dateEpochSeconds: Long,
    val from: MmsAddress? = null,
    val to: List<MmsAddress> = emptyList(),
    val cc: List<MmsAddress> = emptyList(),
    val subject: MmsEncodedText? = null,
    val messageClass: MmsMessageClass = MmsMessageClass.PERSONAL,
    val priority: MmsPriority = MmsPriority.NORMAL,
    val deliveryReport: Boolean? = null,
    val readReport: Boolean? = null,
    val retrieveStatus: MmsRetrieveStatus = MmsRetrieveStatus.OK,
    val retrieveText: MmsEncodedText? = null,
    val contentType: WspContentType,
    val parts: List<MmsPart>,
    val carrierExtensionHeaders: Map<String, String> = emptyMap(),
) : MmsPdu {
    override val messageType: MmsMessageType = MmsMessageType.RETRIEVE_CONF
}

/**
 * `M-Acknowledge.ind` (`0x85`): Client confirmation sent after successful `M-Retrieve.conf` download.
 */
data class AcknowledgeIndPdu(
    val transactionId: String,
    override val mmsVersion: MmsVersion = MmsVersion.V1_2,
    val reportAllowed: Boolean? = null,
) : MmsPdu {
    override val messageType: MmsMessageType = MmsMessageType.ACKNOWLEDGE_IND
}

/**
 * `M-Delivery.ind` (`0x86`): Carrier MMSC delivery report delivered via `WAP_PUSH_DELIVER`.
 */
data class DeliveryIndPdu(
    override val mmsVersion: MmsVersion = MmsVersion.V1_2,
    val messageId: String,
    val to: List<MmsAddress>,
    val dateEpochSeconds: Long,
    val status: MmsDeliveryStatus,
) : MmsPdu {
    override val messageType: MmsMessageType = MmsMessageType.DELIVERY_IND
}

enum class MmsDecodeWarning {
    NON_STANDARD_HEADER_SKIPPED,
    NON_STANDARD_FROM_TOKEN,
    NON_MULTIPART_BODY_WRAPPED,
}

sealed interface MmsDecodeResult {
    data class Success(
        val pdu: MmsPdu,
        val warnings: Set<MmsDecodeWarning> = emptySet(),
    ) : MmsDecodeResult

    data class Rejected(
        val reason: MmsDecodeFailureReason,
        val safeDiagnostic: String,
    ) : MmsDecodeResult
}
