package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.SmsCategory

internal fun parseMmsDownloadState(
    raw: String,
    isMms: Boolean,
): MmsDownloadState =
    MmsDownloadState.entries.firstOrNull { it.name == raw }
        ?: if (isMms) MmsDownloadState.DOWNLOADED else MmsDownloadState.NOT_APPLICABLE

internal fun parseSmsCategory(raw: String): SmsCategory? = SmsCategory.entries.firstOrNull { it.name == raw }

internal fun rulesTokenNewerThan(
    rulesToken: String?,
    maxSummaryUpdatedAtMs: Long,
): Boolean {
    if (rulesToken.isNullOrBlank()) return false
    val parts = rulesToken.split(':')
    if (parts.size != 4) return false
    val maxRuleUpdated = parts[1].toLongOrNull() ?: 0L
    val maxOverrideUpdated = parts[3].toLongOrNull() ?: 0L
    return maxOf(maxRuleUpdated, maxOverrideUpdated) > maxSummaryUpdatedAtMs
}
