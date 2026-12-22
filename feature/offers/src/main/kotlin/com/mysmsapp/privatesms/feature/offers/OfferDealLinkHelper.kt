package com.mysmsapp.privatesms.feature.offers

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.common.UrlRiskLevel
import com.mysmsapp.privatesms.core.common.UrlRiskSignal
import com.mysmsapp.privatesms.core.common.UrlSafetyEngine
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

internal data class OfferDealUrlSpan(
    val start: Int,
    val end: Int,
    val rawText: String,
    val safeUrl: String,
)

enum class OfferDealUrlRiskSignal(
    @StringRes val labelResId: Int,
) {
    INSECURE_HTTP(DesignSystemR.string.url_risk_insecure_http),
    USERINFO_SPOOF(DesignSystemR.string.url_risk_userinfo_spoof),
    IP_HOST(DesignSystemR.string.url_risk_ip_host),
    PUNYCODE_HOST(DesignSystemR.string.url_risk_punycode_host),
    HOMOGLYPH_HOST(DesignSystemR.string.url_risk_homoglyph_host),
    URL_SHORTENER(DesignSystemR.string.url_risk_shortener),
    APK_DOWNLOAD(DesignSystemR.string.url_risk_apk_download),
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

private fun UrlRiskSignal.toOfferDealRiskSignal(): OfferDealUrlRiskSignal =
    when (this) {
        UrlRiskSignal.INSECURE_HTTP -> OfferDealUrlRiskSignal.INSECURE_HTTP
        UrlRiskSignal.USERINFO_SPOOF -> OfferDealUrlRiskSignal.USERINFO_SPOOF
        UrlRiskSignal.IP_HOST -> OfferDealUrlRiskSignal.IP_HOST
        UrlRiskSignal.PUNYCODE_HOST -> OfferDealUrlRiskSignal.PUNYCODE_HOST
        UrlRiskSignal.HOMOGLYPH_HOST -> OfferDealUrlRiskSignal.HOMOGLYPH_HOST
        UrlRiskSignal.URL_SHORTENER -> OfferDealUrlRiskSignal.URL_SHORTENER
        UrlRiskSignal.APK_DOWNLOAD -> OfferDealUrlRiskSignal.APK_DOWNLOAD
    }

private fun UrlRiskLevel.toOfferDealRiskLevel(): OfferDealUrlRiskLevel =
    when (this) {
        UrlRiskLevel.CLEAN -> OfferDealUrlRiskLevel.CLEAN
        UrlRiskLevel.MEDIUM -> OfferDealUrlRiskLevel.MEDIUM
        UrlRiskLevel.HIGH -> OfferDealUrlRiskLevel.HIGH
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
    fun normalizeSafeDealUrl(rawUrl: String?): String? = UrlSafetyEngine.parseStrictHttpUrl(rawUrl)?.normalizedUrl

    fun assessDealUrl(rawUrl: String?): OfferDealUrlAssessment? {
        val parsed = UrlSafetyEngine.parseStrictHttpUrl(rawUrl) ?: return null
        val coreSignals = UrlSafetyEngine.collectRiskSignals(parsed)
        val riskLevel = UrlSafetyEngine.classifyRiskLevel(coreSignals).toOfferDealRiskLevel()
        return OfferDealUrlAssessment(
            normalizedUrl = parsed.normalizedUrl,
            displayUrl = parsed.decodeDisplayUrl(),
            destinationHost = parsed.host,
            riskSignals = coreSignals.map(UrlRiskSignal::toOfferDealRiskSignal),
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
        for (match in UrlSafetyEngine.urlRegex.findAll(text)) {
            val start = match.range.first
            val trimmedEnd = UrlSafetyEngine.trimTrailingPunctuation(text, start, match.range.last + 1)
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
        return Intent(Intent.ACTION_VIEW, normalized.toUri()).apply {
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
}
