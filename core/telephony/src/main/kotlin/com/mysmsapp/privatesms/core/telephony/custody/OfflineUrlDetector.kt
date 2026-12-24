package com.mysmsapp.privatesms.core.telephony.custody

import java.util.regex.Pattern

/**
 * Deterministic, 100% offline URL detector for unknown-sender link quarantine.
 *
 * Matches `http://`, `https://`, `www.`, or bare domain-with-path URLs (e.g., `bit.ly/abc123`,
 * `verify-bank.co.in/kyc`) without any network calls, DNS lookups, URL prefetching, or logging.
 */
object OfflineUrlDetector {
    private const val PREFIX = """(?:^|[\s(\["'<:=])"""
    private const val USERINFO = """(?:[^\s@/?#<>()\[\]"']{1,128}@)?"""
    private const val HOST_LABEL = """[\p{L}\p{N}](?:[\p{L}\p{N}-]{0,61}[\p{L}\p{N}])?"""
    private const val TLD = """(?:xn--[a-z0-9-]{2,59}|\p{L}{2,24})"""
    private const val IPV6_HOST = """\[[0-9a-f:.]+\]"""
    private const val OPTIONAL_PORT_AND_PATH = """(?::\d{1,5})?(?:/[^\s<>()\[\]"']*)?"""

    private val SCHEME_OR_WWW_URL_PATTERN: Pattern =
        Pattern.compile(
            """$PREFIX(?:https?://$USERINFO(?:$HOST_LABEL(?:\.$HOST_LABEL)+|$IPV6_HOST)$OPTIONAL_PORT_AND_PATH""" +
                """|www\.(?:$HOST_LABEL\.)+$TLD$OPTIONAL_PORT_AND_PATH)""",
            Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CHARACTER_CLASS,
        )

    private val BARE_DOMAIN_WITH_PATH_PATTERN: Pattern =
        Pattern.compile(
            """$PREFIX(?:$HOST_LABEL\.)+$TLD/[^\s<>()\[\]"']+""",
            Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CHARACTER_CLASS,
        )

    fun containsUrl(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        return SCHEME_OR_WWW_URL_PATTERN.matcher(text).find() ||
            BARE_DOMAIN_WITH_PATH_PATTERN.matcher(text).find()
    }
}
