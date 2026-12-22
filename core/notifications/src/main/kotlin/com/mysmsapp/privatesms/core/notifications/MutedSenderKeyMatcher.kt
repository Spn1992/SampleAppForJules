package com.mysmsapp.privatesms.core.notifications

import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer

internal fun matchesMutedSenderKey(
    rawThreadKey: String,
    lowerSender: String,
    normalizedSender: String,
): Boolean {
    val rawKey = rawThreadKey.trim()
    if (rawKey.startsWith("thread:", ignoreCase = true)) return false
    val candidateSender =
        if (rawKey.startsWith("sender:", ignoreCase = true)) {
            rawKey.substring("sender:".length).trim()
        } else {
            rawKey
        }
    if (candidateSender.isEmpty()) return false
    if (candidateSender.equals(lowerSender, ignoreCase = true)) return true
    if (normalizedSender.isEmpty()) return false
    val normalizedCandidate = SenderAddressNormalizer.DEFAULT.normalize(candidateSender)
    return normalizedCandidate.isNotEmpty() && normalizedCandidate == normalizedSender
}
