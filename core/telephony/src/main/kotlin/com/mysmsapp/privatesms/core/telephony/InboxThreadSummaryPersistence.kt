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
    if (parts.size < 4 || parts.size % 2 != 0) return false
    var maxUpdatedAt = 0L
    for (index in 1 until parts.size step 2) {
        val updatedAt = parts[index].toLongOrNull() ?: 0L
        if (updatedAt > maxUpdatedAt) {
            maxUpdatedAt = updatedAt
        }
    }
    return maxUpdatedAt > maxSummaryUpdatedAtMs
}
