package com.mysmsapp.privatesms.core.telephony.custody

import android.net.Uri

/**
 * Internal URI contract for Private Vault outbound SMS messages (`privatevault://sms/<messageMetaId>`).
 *
 * Vault-originated outbound SMS messages are persisted strictly in encrypted SQLCipher tables
 * (`message_meta` + `archived_sms_envelope`) with `providerMessageId = null` and NEVER written to
 * Android's public `Telephony.Sms` provider. Using this internal URI lets carrier send-status and
 * delivery-status `PendingIntent` broadcasts correlate single-part and multi-part outcomes back to
 * the encrypted vault row without touching `content://sms`.
 */
object VaultSmsUriContract {
    const val SCHEME: String = "privatevault"
    const val HOST: String = "sms"

    fun buildUri(messageMetaId: Long): Uri {
        require(messageMetaId > 0L) { "Vault messageMetaId must be positive: $messageMetaId" }
        return Uri
            .Builder()
            .scheme(SCHEME)
            .authority(HOST)
            .appendPath(messageMetaId.toString())
            .build()
    }

    fun isVaultSmsUri(uri: Uri?): Boolean = parseMessageMetaId(uri) != null

    fun parseMessageMetaId(uri: Uri?): Long? {
        if (uri == null) return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        if (!HOST.equals(uri.authority, ignoreCase = true)) return null
        val idSegment = uri.lastPathSegment ?: return null
        return idSegment.toLongOrNull()?.takeIf { it > 0L }
    }
}

/**
 * Internal URI contract for Private Vault outbound MMS messages (`privatevault://mms/<messageMetaId>`).
 *
 * Vault-originated outbound MMS messages are persisted strictly in encrypted SQLCipher tables
 * (`message_meta` + `archived_mms_pdu` + `archived_mms_addr` + `archived_mms_part`) with
 * `providerMessageId = null` and NEVER written to Android's public `Telephony.Mms` provider.
 */
object VaultMmsUriContract {
    const val SCHEME: String = "privatevault"
    const val HOST: String = "mms"

    fun buildUri(messageMetaId: Long): Uri {
        require(messageMetaId > 0L) { "Vault messageMetaId must be positive: $messageMetaId" }
        return Uri
            .Builder()
            .scheme(SCHEME)
            .authority(HOST)
            .appendPath(messageMetaId.toString())
            .build()
    }

    fun isVaultMmsUri(uri: Uri?): Boolean = parseMessageMetaId(uri) != null

    fun parseMessageMetaId(uri: Uri?): Long? {
        if (uri == null) return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        if (!HOST.equals(uri.authority, ignoreCase = true)) return null
        val idSegment = uri.lastPathSegment ?: return null
        return idSegment.toLongOrNull()?.takeIf { it > 0L }
    }
}
