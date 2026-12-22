package com.mysmsapp.privatesms.core.security

import kotlinx.serialization.Serializable

/**
 * Lock surface where a failed PIN verification occurred.
 */
@Serializable
enum class PinIntrusionSurface {
    VAULT,
    APP_LOCK,
    ACTION_ONLY,
    FINANCE,
}

/**
 * Encrypted-at-rest record of a single failed PIN verification attempt.
 *
 * Stores only the epoch timestamp and lock surface — never entered PIN digits,
 * hashes, or raw credentials.
 */
@Serializable
data class PinIntrusionAuditEntry(
    val timestampMillis: Long,
    val surface: PinIntrusionSurface,
) {
    companion object {
        const val MAX_AUDIT_ENTRIES = 20
    }
}
