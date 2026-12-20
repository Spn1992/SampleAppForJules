package com.mysmsapp.privatesms.feature.offers

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

internal data class OfferDealUrlSpan(
    val start: Int,
    val end: Int,
    val rawText: String,
    val safeUrl: String,
)

enum class OfferDealUrlRiskSignal(
    @StringRes val labelResId: Int,
) {
    INSECURE_HTTP(R.string.offers_url_risk_insecure_http),
    USERINFO_SPOOF(R.string.offers_url_risk_userinfo_spoof),
    IP_HOST(R.string.offers_url_risk_ip_host),
    PUNYCODE_HOST(R.string.offers_url_risk_punycode_host),
    HOMOGLYPH_HOST(R.string.offers_url_risk_homoglyph_host),
    URL_SHORTENER(R.string.offers_url_risk_shortener),
    APK_DOWNLOAD(R.string.offers_url_risk_apk_download),
}

enum class OfferDealUrlRiskLevel {
    CLEAN,
    MEDIUM,
    HIGH,
}

data class OfferDealUrlAssessment(
    val normalizedUrl: String,
    val displayUrl: String,
    val destinationHost: String,
    val riskSignals: List<OfferDealUrlRiskSignal>,
    val riskLevel: OfferDealUrlRiskLevel,
) {
    val isHighRisk: Boolean
        get() = riskLevel == OfferDealUrlRiskLevel.HIGH

    val hasWarnings: Boolean
        get() = riskSignals.isNotEmpty()
}

private const val MAX_ASCII_CODE = 0x7F

private val ipv4HostRegex = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

private val allowedDealUrlSchemes = setOf("http", "https")

private val highRiskDealUrlSignals =
    setOf(
        OfferDealUrlRiskSignal.USERINFO_SPOOF,
        OfferDealUrlRiskSignal.PUNYCODE_HOST,
        OfferDealUrlRiskSignal.HOMOGLYPH_HOST,
        OfferDealUrlRiskSignal.IP_HOST,
        OfferDealUrlRiskSignal.APK_DOWNLOAD,
    )

private val dealUrlShortenerHosts =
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

private data class ParsedDealUrlComponents(
    val normalizedUrl: String,
    val scheme: String,
    val host: String,
    val path: String,
    val hasUserinfo: Boolean,
) {
    companion object {
        fun parse(rawUrl: String?): ParsedDealUrlComponents? {
            val trimmed = rawUrl?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            val candidate =
                if (trimmed.startsWith("www.", ignoreCase = true)) {
                    "https://$trimmed"
                } else {
                    trimmed
                }
            val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme !in allowedDealUrlSchemes) return null
            val rawAuthority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
            val extractedHost =
                uri.host
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.lowercase(Locale.ROOT)
                    ?: extractHostFromAuthority(rawAuthority)
            if (!isValidDestinationHost(extractedHost)) return null
            val hasUserinfo = !uri.rawUserInfo.isNullOrEmpty() || '@' in rawAuthority
            val path = uri.path?.lowercase(Locale.ROOT).orEmpty()
            return ParsedDealUrlComponents(
                normalizedUrl = candidate,
                scheme = scheme,
                host = extractedHost,
                path = path,
                hasUserinfo = hasUserinfo,
            )
        }

        private fun extractHostFromAuthority(rawAuthority: String): String {
            val hostPort = rawAuthority.substringAfterLast('@')
            val host =
                if (hostPort.startsWith("[")) {
                    val closingBracket = hostPort.indexOf(']')
                    if (closingBracket > 0) {
                        hostPort.substring(0, closingBracket + 1)
                    } else {
                        ""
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

        private fun isBracketedIpv6Host(host: String): Boolean =
            host.startsWith("[") && host.endsWith("]") && host.length > 2 && host.contains(':')
    }
}

private fun collectDealUrlRiskSignals(parsed: ParsedDealUrlComponents): List<OfferDealUrlRiskSignal> {
    val lowerNormalized = parsed.normalizedUrl.lowercase(Locale.ROOT)
    val pathWithoutQueryOrFragment = lowerNormalized.substringBefore('#').substringBefore('?')
    return buildList {
        if (parsed.scheme == "http" || lowerNormalized.startsWith("http://")) {
            add(OfferDealUrlRiskSignal.INSECURE_HTTP)
        }
        if (parsed.hasUserinfo) {
            add(OfferDealUrlRiskSignal.USERINFO_SPOOF)
        }
        if (isIpAddressHost(parsed.host)) {
            add(OfferDealUrlRiskSignal.IP_HOST)
        }
        if (parsed.host.split('.').any { it.startsWith("xn--") }) {
            add(OfferDealUrlRiskSignal.PUNYCODE_HOST)
        }
        if (parsed.host.any { it.code > MAX_ASCII_CODE }) {
            add(OfferDealUrlRiskSignal.HOMOGLYPH_HOST)
        }
        if (isShortenerHost(parsed.host)) {
            add(OfferDealUrlRiskSignal.URL_SHORTENER)
        }
        if (parsed.path.endsWith(".apk") || pathWithoutQueryOrFragment.endsWith(".apk")) {
            add(OfferDealUrlRiskSignal.APK_DOWNLOAD)
        }
    }
}

private fun classifyDealUrlRiskLevel(signals: List<OfferDealUrlRiskSignal>): OfferDealUrlRiskLevel =
    when {
        signals.any { it in highRiskDealUrlSignals } -> OfferDealUrlRiskLevel.HIGH
        signals.isNotEmpty() -> OfferDealUrlRiskLevel.MEDIUM
        else -> OfferDealUrlRiskLevel.CLEAN
    }

private fun isIpAddressHost(host: String): Boolean {
    if (host.isEmpty()) return false
    if (ipv4HostRegex.matches(host)) return true
    return host.contains(':')
}

private fun isShortenerHost(host: String): Boolean {
    if (host.isEmpty()) return false
    val normalizedHost = host.trimEnd('.').removePrefix("www.")
    return normalizedHost in dealUrlShortenerHosts ||
        dealUrlShortenerHosts.any { shortener -> normalizedHost.endsWith(".$shortener") }
}

/**
 * Pure offline helper for extracting, validating, assessing risk signals, and safely launching
 * merchant deal URLs from persisted `ExtractedOfferEntity.dealUrl` or promotional
 * `sourceBodyPreview` text.
 *
 * Security & privacy guardrails (SPEC.md Section 4.9, SECURITY.md Threat 7):
 * - Strictly allows only well-formed `http` and `https` URLs with a valid non-blank host.
 * - Evaluates seven offline phishing/malware risk signals and extracts the true destination host.
 * - Never auto-opens links; UI must always show the risk assessment and full destination URL in a
 *   confirmation dialog before calling [launchDealUrlIntent].
 * - Never performs network calls and never logs SMS bodies, raw URLs, or destination hosts.
 */
object OfferDealLinkHelper {
    private val urlRegex =
        Regex(
            pattern = """(?i)\b((?:https?://|www\.)[^\s<>()\[\]{}"'|^`\\]+)""",
        )

    private val trailingPunctuation = setOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '"', '\'')

    fun normalizeSafeDealUrl(rawUrl: String?): String? = ParsedDealUrlComponents.parse(rawUrl)?.normalizedUrl

    fun assessDealUrl(rawUrl: String?): OfferDealUrlAssessment? {
        val parsed = ParsedDealUrlComponents.parse(rawUrl) ?: return null
        val signals = collectDealUrlRiskSignals(parsed)
        val riskLevel = classifyDealUrlRiskLevel(signals)
        val displayUrl =
            runCatching {
                URLDecoder.decode(parsed.normalizedUrl, "UTF-8")
            }.getOrDefault(parsed.normalizedUrl)
        return OfferDealUrlAssessment(
            normalizedUrl = parsed.normalizedUrl,
            displayUrl = displayUrl,
            destinationHost = parsed.host,
            riskSignals = signals,
            riskLevel = riskLevel,
        )
    }

    fun extractFirstDealUrl(text: String): String? = detectDealUrlSpans(text).firstOrNull()?.safeUrl

    fun resolveDealUrl(
        persistedDealUrl: String?,
        sourceBodyPreview: String,
    ): String? = normalizeSafeDealUrl(persistedDealUrl) ?: extractFirstDealUrl(sourceBodyPreview)

    internal fun detectDealUrlSpans(text: String): List<OfferDealUrlSpan> {
        if (text.isBlank()) return emptyList()
        val spans = ArrayList<OfferDealUrlSpan>()
        for (match in urlRegex.findAll(text)) {
            val start = match.range.first
            val trimmedEnd = trimTrailingPunctuation(text, start, match.range.last + 1)
            if (trimmedEnd <= start) continue
            val raw = text.substring(start, trimmedEnd)
            val safeUrl = normalizeSafeDealUrl(raw) ?: continue
            spans +=
                OfferDealUrlSpan(
                    start = start,
                    end = trimmedEnd,
                    rawText = raw,
                    safeUrl = safeUrl,
                )
        }
        return spans
    }

    fun createDealUrlIntent(
        context: Context,
        safeUrl: String,
    ): Intent? {
        val normalized = normalizeSafeDealUrl(safeUrl) ?: return null
        return Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun launchDealUrlIntent(
        context: Context,
        safeUrl: String,
    ): Boolean {
        val intent = createDealUrlIntent(context, safeUrl) ?: return false
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun trimTrailingPunctuation(
        text: String,
        start: Int,
        end: Int,
    ): Int {
        var cursor = end
        while (cursor > start && text[cursor - 1] in trailingPunctuation) {
            if (text[cursor - 1] == ')' && text.substring(start, cursor - 1).contains('(')) {
                break
            }
            cursor -= 1
        }
        return cursor
    }
}
