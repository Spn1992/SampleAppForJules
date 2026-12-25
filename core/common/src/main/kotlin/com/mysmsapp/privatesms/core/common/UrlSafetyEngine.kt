package com.mysmsapp.privatesms.core.common

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * Offline phishing and malware risk signals detected from a parsed URL or domain.
 */
enum class UrlRiskSignal {
    INSECURE_HTTP,
    USERINFO_SPOOF,
    IP_HOST,
    PUNYCODE_HOST,
    HOMOGLYPH_HOST,
    URL_SHORTENER,
    APK_DOWNLOAD,
}

/**
 * Canonical risk severity classification derived from a set of [UrlRiskSignal]s.
 */
enum class UrlRiskLevel {
    CLEAN,
    MEDIUM,
    HIGH,
}

/**
 * Components extracted from a candidate URL by [UrlSafetyEngine].
 */
data class ParsedUrlComponents(
    val normalizedUrl: String,
    val scheme: String,
    val host: String,
    val path: String,
    val isStrictlyValid: Boolean,
    val hasUserinfo: Boolean,
) {
    fun decodeDisplayUrl(): String =
        runCatching {
            URLDecoder.decode(normalizedUrl, Charsets.UTF_8.name())
        }.getOrDefault(normalizedUrl)
}

/**
 * Pure Kotlin offline URL parsing and risk analysis engine shared across feature modules.
 *
 * Performs zero network calls, zero telemetry, and zero logging of raw URLs or hosts.
 */
object UrlSafetyEngine {
    private const val MAX_ASCII_CODE = 0x7F

    private val ipv4HostRegex = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
    private val allowedHttpSchemes = setOf("http", "https")

    private val spoofingSignals =
        setOf(
            UrlRiskSignal.USERINFO_SPOOF,
            UrlRiskSignal.HOMOGLYPH_HOST,
            UrlRiskSignal.PUNYCODE_HOST,
        )

    private val highRiskSignals =
        setOf(
            UrlRiskSignal.USERINFO_SPOOF,
            UrlRiskSignal.PUNYCODE_HOST,
            UrlRiskSignal.HOMOGLYPH_HOST,
            UrlRiskSignal.IP_HOST,
            UrlRiskSignal.APK_DOWNLOAD,
        )

    val urlRegex: Regex =
        Regex(
            pattern = """(?i)\b((?:https?://|www\.)[^\s<>()\[\]{}"'|^`\\]+)""",
        )

    val trailingPunctuation: Set<Char> =
        setOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '"', '\'')

    val urlShortenerHosts: Set<String> =
        setOf(
            "bit.ly",
            "tinyurl.com",
            "t.co",
            "goo.gl",
            "rb.gy",
            "cutt.ly",
            "is.gd",
            "ow.ly",
            "buff.ly",
            "shorturl.at",
            "rebrand.ly",
            "tiny.cc",
            "lnkd.in",
            "s.id",
            "v.gd",
            "u.to",
            "bl.ink",
            "short.io",
        )

    fun normalizeUrlCandidate(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        return if (trimmed.startsWith("www.", ignoreCase = true)) {
            "https://$trimmed"
        } else {
            trimmed
        }
    }

    fun trimTrailingPunctuation(
        text: String,
        start: Int,
        initialEnd: Int,
    ): Int {
        var end = initialEnd
        while (end > start && text[end - 1] in trailingPunctuation) {
            // Preserve balanced closing paren if URL itself contains an opening paren
            if (text[end - 1] == ')' && text.substring(start, end - 1).contains('(')) {
                break
            }
            end--
        }
        return end
    }

    /**
     * Parses [rawUrl] using `java.net.URI` and falls back to manual authority/path extraction when
     * `URI` throws or returns a blank host so malformed and non-ASCII homoglyph URLs still surface
     * their destination host and risk signals with [ParsedUrlComponents.isStrictlyValid] = `false`.
     */
    fun parseWithFallback(rawUrl: String): ParsedUrlComponents {
        val normalized = normalizeUrlCandidate(rawUrl)
        val strictUri = runCatching { URI(normalized) }.getOrNull()
        val strictHost = strictUri?.host
        if (strictUri != null && !strictHost.isNullOrBlank()) {
            val hasUserinfo =
                !strictUri.rawUserInfo.isNullOrEmpty() ||
                    strictUri.rawAuthority?.contains('@') == true
            return ParsedUrlComponents(
                normalizedUrl = normalized,
                scheme = strictUri.scheme?.lowercase(Locale.ROOT).orEmpty(),
                host = strictHost.lowercase(Locale.ROOT),
                path = strictUri.path?.lowercase(Locale.ROOT).orEmpty(),
                isStrictlyValid = true,
                hasUserinfo = hasUserinfo,
            )
        }
        return parseFallback(normalized)
    }

    /**
     * Strictly parses [rawUrl], requiring a valid `http` or `https` `java.net.URI` and a valid
     * destination host. Returns `null` for malformed, blank, or non-HTTP(S) inputs.
     */
    fun parseStrictHttpUrl(rawUrl: String?): ParsedUrlComponents? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val candidate = normalizeUrlCandidate(trimmed)
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme !in allowedHttpSchemes) return null
        val rawAuthority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
        val extractedHost =
            uri.host
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.lowercase(Locale.ROOT)
                ?: extractHostFromAuthority(rawAuthority, strictBrackets = true)
        if (!isValidDestinationHost(extractedHost)) return null
        val hasUserinfo = !uri.rawUserInfo.isNullOrEmpty() || '@' in rawAuthority
        val path = uri.path?.lowercase(Locale.ROOT).orEmpty()
        return ParsedUrlComponents(
            normalizedUrl = candidate,
            scheme = scheme,
            host = extractedHost,
            path = path,
            isStrictlyValid = true,
            hasUserinfo = hasUserinfo,
        )
    }

    fun isIpAddressHost(host: String): Boolean {
        if (host.isEmpty()) return false
        if (ipv4HostRegex.matches(host)) return true
        // IPv6 literal in URI host is wrapped in brackets or contains colons
        return host.contains(':')
    }

    fun isShortenerHost(host: String): Boolean {
        if (host.isEmpty()) return false
        val normalizedHost = host.trimEnd('.').removePrefix("www.")
        return normalizedHost in urlShortenerHosts ||
            urlShortenerHosts.any { shortener -> normalizedHost.endsWith(".$shortener") }
    }

    fun collectDomainSpoofSignals(host: String): List<UrlRiskSignal> =
        buildList {
            if (host.split('.').any { it.startsWith("xn--") }) {
                add(UrlRiskSignal.PUNYCODE_HOST)
            }
            if (host.any { it.code > MAX_ASCII_CODE }) {
                add(UrlRiskSignal.HOMOGLYPH_HOST)
            }
        }

    fun collectRiskSignals(parsed: ParsedUrlComponents): List<UrlRiskSignal> {
        val lowerNormalized = parsed.normalizedUrl.lowercase(Locale.ROOT)
        val pathWithoutQueryOrFragment = lowerNormalized.substringBefore('#').substringBefore('?')
        return buildList {
            if (parsed.scheme == "http" || lowerNormalized.startsWith("http://")) {
                add(UrlRiskSignal.INSECURE_HTTP)
            }
            if (parsed.hasUserinfo) {
                add(UrlRiskSignal.USERINFO_SPOOF)
            }
            if (isIpAddressHost(parsed.host)) {
                add(UrlRiskSignal.IP_HOST)
            }
            addAll(collectDomainSpoofSignals(parsed.host))
            if (isShortenerHost(parsed.host)) {
                add(UrlRiskSignal.URL_SHORTENER)
            }
            if (parsed.path.endsWith(".apk") || pathWithoutQueryOrFragment.endsWith(".apk")) {
                add(UrlRiskSignal.APK_DOWNLOAD)
            }
        }
    }

    /**
     * Returns `true` when [signals] contains a host-spoofing indicator
     * ([UrlRiskSignal.USERINFO_SPOOF], [UrlRiskSignal.HOMOGLYPH_HOST], or [UrlRiskSignal.PUNYCODE_HOST]).
     */
    fun hasSpoofingSignal(signals: Collection<UrlRiskSignal>): Boolean = signals.any { it in spoofingSignals }

    /**
     * Classifies [signals] into [UrlRiskLevel.HIGH], [UrlRiskLevel.MEDIUM], or [UrlRiskLevel.CLEAN].
     */
    fun classifyRiskLevel(signals: Collection<UrlRiskSignal>): UrlRiskLevel =
        when {
            signals.any { it in highRiskSignals } -> UrlRiskLevel.HIGH
            signals.isNotEmpty() -> UrlRiskLevel.MEDIUM
            else -> UrlRiskLevel.CLEAN
        }
}

private fun parseFallback(normalized: String): ParsedUrlComponents {
    val schemeEnd = normalized.indexOf("://")
    val scheme =
        if (schemeEnd > 0) {
            normalized.substring(0, schemeEnd).lowercase(Locale.ROOT)
        } else {
            ""
        }
    val afterScheme =
        if (schemeEnd >= 0) {
            normalized.substring(schemeEnd + 3)
        } else {
            normalized
        }
    val authorityEnd =
        afterScheme
            .indexOfAny(charArrayOf('/', '?', '#'))
            .let { if (it < 0) afterScheme.length else it }
    val rawAuthority = afterScheme.substring(0, authorityEnd)
    val remainder = afterScheme.substring(authorityEnd)
    val path =
        if (remainder.startsWith("/")) {
            remainder.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        } else {
            ""
        }
    return ParsedUrlComponents(
        normalizedUrl = normalized,
        scheme = scheme,
        host = extractHostFromAuthority(rawAuthority, strictBrackets = false),
        path = path,
        isStrictlyValid = false,
        hasUserinfo = '@' in rawAuthority,
    )
}

private fun extractHostFromAuthority(
    rawAuthority: String,
    strictBrackets: Boolean,
): String {
    val hostPort = rawAuthority.substringAfterLast('@')
    val host =
        if (hostPort.startsWith("[")) {
            val closingBracket = hostPort.indexOf(']')
            when {
                closingBracket > 0 -> hostPort.substring(0, closingBracket + 1)
                strictBrackets -> ""
                else -> hostPort
            }
        } else {
            hostPort.substringBefore(':')
        }
    return host.trim().lowercase(Locale.ROOT)
}

private fun isValidDestinationHost(host: String): Boolean {
    if (host.isEmpty() || host.any(Char::isWhitespace)) return false
    if (isBracketedIpv6Host(host)) return true
    val trimmedTrailingDot = host.trimEnd('.')
    if (trimmedTrailingDot.isEmpty() || !trimmedTrailingDot.contains('.')) return false
    if (trimmedTrailingDot.startsWith('.') || trimmedTrailingDot.contains("..")) return false
    return true
}

private fun isBracketedIpv6Host(host: String): Boolean = host.startsWith("[") && host.endsWith("]") && host.length > 2 && host.contains(':')
