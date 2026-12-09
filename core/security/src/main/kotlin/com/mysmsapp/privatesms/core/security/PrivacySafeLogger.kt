package com.mysmsapp.privatesms.core.security

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger as CanonicalPrivacySafeLogger
import com.mysmsapp.privatesms.core.logging.SafeLogEntry as CanonicalSafeLogEntry

typealias SafeLogEntry = CanonicalSafeLogEntry

@Deprecated("Use com.mysmsapp.privatesms.core.logging.StructuredLogger instead")
interface PrivacySafeLogger {
    fun info(event: String, attributes: Map<String, String> = emptyMap())
    fun warn(event: String, attributes: Map<String, String> = emptyMap())
    fun error(event: String, attributes: Map<String, String> = emptyMap())
}

/**
 * Phase 2 compatibility adapter delegating to the canonical Hilt-bound [CanonicalPrivacySafeLogger]
 * in `:core:logging`.
 */
@Deprecated("Use com.mysmsapp.privatesms.core.logging.PrivacySafeLogger instead")
class RedactingPrivacySafeLogger(
    private val delegate: CanonicalPrivacySafeLogger = CanonicalPrivacySafeLogger(),
) : PrivacySafeLogger {

    fun recordedEntries(): List<SafeLogEntry> = delegate.recordedEntries()

    override fun info(event: String, attributes: Map<String, String>) {
        delegate.info(event, attributes)
    }

    override fun warn(event: String, attributes: Map<String, String>) {
        delegate.warn(event, attributes)
    }

    override fun error(event: String, attributes: Map<String, String>) {
        delegate.error(event, attributes)
    }
}
