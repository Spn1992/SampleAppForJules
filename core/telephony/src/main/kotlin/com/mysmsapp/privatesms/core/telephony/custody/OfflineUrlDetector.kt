package com.mysmsapp.privatesms.core.telephony.custody

import java.util.regex.Pattern

/**
 * Deterministic, 100% offline URL detector for unknown-sender link quarantine.
 *
 * Matches `http://`, `https://`, `www.`, or bare domain-with-path URLs (e.g., `bit.ly/abc123`,
 * `verify-bank.co.in/kyc`) without any network calls, DNS lookups, URL prefetching, or logging.
 */
object OfflineUrlDetector {
    private val SCHEME_OR_WWW_URL_PATTERN: Pattern =
        Pattern.compile(
            """(?:^|[\s(\["'<])(?:https?://[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+(?::\d{1,5})?(?:/[^\s<>()\[\]"']*)?|www\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z]{2,24})+(?::\d{1,5})?(?:/[^\s<>()\[\]"']*)?)""",
            Pattern.CASE_INSENSITIVE,
        )

    private val BARE_DOMAIN_WITH_PATH_PATTERN: Pattern =
        Pattern.compile(
            """(?:^|[\s(\["'<])(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,24}/[^\s<>()\[\]"']+""",
            Pattern.CASE_INSENSITIVE,
        )

    fun containsUrl(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        return SCHEME_OR_WWW_URL_PATTERN.matcher(text).find() ||
            BARE_DOMAIN_WITH_PATH_PATTERN.matcher(text).find()
    }
}
