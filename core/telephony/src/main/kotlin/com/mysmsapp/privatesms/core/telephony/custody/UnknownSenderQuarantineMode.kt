package com.mysmsapp.privatesms.core.telephony.custody

import java.util.Locale

/**
 * Three-state quarantine policy for messages from unknown (non-contact) senders.
 *
 * Stored in `AppMetadataDao` under [TelephonyMetadataPreferenceReader.KEY_QUARANTINE_UNKNOWN_SENDERS]
 * using backward-compatible values (`"false"` -> [OFF], `"links_only"` -> [LINKS_ONLY], `"true"` -> [ALL]).
 */
enum class UnknownSenderQuarantineMode {
    OFF,
    LINKS_ONLY,
    ALL,
    ;

    val isEnabled: Boolean
        get() = this != OFF

    fun toMetadataValue(): String =
        when (this) {
            OFF -> METADATA_VALUE_OFF
            LINKS_ONLY -> METADATA_VALUE_LINKS_ONLY
            ALL -> METADATA_VALUE_ALL
        }

    companion object {
        const val METADATA_VALUE_OFF = "false"
        const val METADATA_VALUE_LINKS_ONLY = "links_only"
        const val METADATA_VALUE_ALL = "true"

        fun fromMetadataValue(rawValue: String?): UnknownSenderQuarantineMode =
            when (rawValue?.trim()?.lowercase(Locale.ROOT)) {
                METADATA_VALUE_ALL, "all" -> ALL
                METADATA_VALUE_LINKS_ONLY, "links" -> LINKS_ONLY
                else -> OFF
            }
    }
}
