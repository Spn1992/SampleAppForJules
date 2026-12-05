package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.telephony.EpochMillis

/**
 * Canonical protocol-aware `SHA-256` fingerprint (64 lowercase hex characters) used to deduplicate
 * SMS and MMS records during backup restore and import without collisions or truncation mismatches.
 */
@JvmInline
value class RestoreFingerprint(val value: String) {
    init {
        require(value.length == SHA256_HEX_LENGTH && value.all { it in '0'..'9' || it in 'a'..'f' }) {
            "RestoreFingerprint must be a 64-character lowercase hexadecimal SHA-256 digest"
        }
    }

    companion object {
        const val SHA256_HEX_LENGTH: Int = 64
    }
}

/**
 * Canonical input fields for hashing an SMS message row.
 */
data class SmsFingerprintInput(
    val address: String,
    val timestamp: EpochMillis,
    val body: String,
)

/**
 * Participant address entry from `Telephony.Mms.Addr` (`content://mms/<id>/addr`).
 *
 * Common OMA MMS PDU address role types (`PduHeaders`):
 * - [TYPE_BCC] (`129`)
 * - [TYPE_CC] (`130`)
 * - [TYPE_FROM] (`137`)
 * - [TYPE_TO] (`151`)
 */
data class MmsAddressRole(
    val type: Int,
    val address: String,
) {
    companion object {
        const val TYPE_BCC: Int = 129
        const val TYPE_CC: Int = 130
        const val TYPE_FROM: Int = 137
        const val TYPE_TO: Int = 151
    }
}

/**
 * Digest of an individual `Telephony.Mms.Part` row (`content://mms/<id>/part`).
 */
data class MmsPartDigest(
    val contentType: String,
    val payloadSha256Hex: String,
)

/**
 * Canonical input fields for hashing an MMS message row and its `Addr` and `Part` child tables.
 */
data class MmsFingerprintInput(
    val messageId: String? = null,
    val transactionId: String? = null,
    val timestamp: EpochMillis,
    val addresses: List<MmsAddressRole>,
    val parts: List<MmsPartDigest>,
)
