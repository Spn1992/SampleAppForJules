package com.rupeevault.privatesms.core.common

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger

/**
 * Phase 2 compatibility adapter delegating to the canonical Hilt-bound [PrivacySafeLogger] in `:core:logging`.
 */
@Deprecated("Use com.mysmsapp.privatesms.core.logging.PrivacySafeLogger instead")
class SafeLogger(
    sink: (String) -> Unit = {},
) {
    private val delegate: PrivacySafeLogger = PrivacySafeLogger(sink = sink)

    fun info(event: String, attributes: Map<String, String> = emptyMap()) {
        delegate.info(event, attributes)
    }
}
