package com.mysmsapp.privatesms.feature.compose

/**
 * Carrier-safe MMS subject length cap matching AOSP's default `MmsConfig.DEFAULT_MAX_SUBJECT_LENGTH`.
 */
const val MMS_SUBJECT_MAX_LENGTH: Int = 40

/**
 * Strips line breaks from MMS subject input and enforces [maxLength].
 */
fun sanitizeMmsSubjectInput(
    raw: String,
    maxLength: Int = MMS_SUBJECT_MAX_LENGTH,
): String =
    raw
        .filterNot { ch ->
            ch == '\n' || ch == '\r' || ch == '\u0085' || ch == '\u2028' || ch == '\u2029'
        }.take(maxLength.coerceAtLeast(0))

/**
 * Normalizes an authored MMS subject for transport submission, returning `null` if blank.
 */
fun normalizeMmsSubjectForSend(
    raw: String?,
    maxLength: Int = MMS_SUBJECT_MAX_LENGTH,
): String? {
    if (raw.isNullOrBlank()) return null
    return sanitizeMmsSubjectInput(raw, maxLength).trim().takeIf { it.isNotEmpty() }
}

/**
 * Removes the leading `"<subject> · "` prefix (or exact subject-only string) that
 * `TelephonyThreadMmsHelpers` synthesizes into `ThreadSmsRecord.body` so message bubbles can render
 * the subject as a dedicated header without duplicating it inside the body.
 */
fun stripDuplicatedMmsSubjectFromBody(
    body: String,
    subject: String?,
): String {
    val trimmedSubject = subject?.trim()?.takeIf { it.isNotEmpty() } ?: return body
    val trimmedBody = body.trim()
    if (trimmedBody == trimmedSubject) return ""
    val middotPrefix = "$trimmedSubject · "
    return when {
        body.startsWith(middotPrefix) -> body.removePrefix(middotPrefix)
        trimmedBody.startsWith(middotPrefix) -> trimmedBody.removePrefix(middotPrefix)
        else -> body
    }
}
