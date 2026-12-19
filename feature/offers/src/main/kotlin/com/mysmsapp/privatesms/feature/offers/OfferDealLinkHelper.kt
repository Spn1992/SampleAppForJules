package com.mysmsapp.privatesms.feature.offers

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.net.URI
import java.util.Locale

internal data class OfferDealUrlSpan(
    val start: Int,
    val end: Int,
    val rawText: String,
    val safeUrl: String,
)

/**
 * Pure offline helper for extracting, validating, and safely launching merchant deal URLs
 * from persisted `ExtractedOfferEntity.dealUrl` or promotional `sourceBodyPreview` text.
 *
 * Security & privacy guardrails (SPEC.md Section 4.9):
 * - Strictly allows only `http` and `https` schemes with a non-blank host.
 * - Never auto-opens links; UI must always show the full destination URL in a confirmation dialog
 *   before calling [launchDealUrlIntent].
 * - Never logs SMS bodies or URLs.
 */
object OfferDealLinkHelper {
    private val urlRegex =
        Regex(
            pattern = """(?i)\b((?:https?://|www\.)[^\s<>()\[\]{}"'|^`\\]+)""",
        )

    private val trailingPunctuation = setOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '"', '\'')

    private val allowedSchemes = setOf("http", "https")

    fun normalizeSafeDealUrl(rawUrl: String?): String? {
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
        if (scheme !in allowedSchemes) return null
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty() || !host.contains('.')) return null
        return candidate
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
            cursor -= 1
        }
        return cursor
    }
}
