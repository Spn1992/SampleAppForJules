package com.mysmsapp.privatesms.core.telephony

import android.content.Intent
import android.net.Uri
import android.provider.Telephony
import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.model.ComposeDraftPayload
import java.util.Locale

/**
 * Extracts active SIM subscription IDs across Android 8.0–15 (`minSdk 26` to `targetSdk 35`)
 * telephony broadcast and service intents without requiring `READ_PHONE_STATE`.
 */
object SubscriptionIdExtractor {
    private const val EXTRA_LEGACY_SUBSCRIPTION = "subscription"

    fun extractSubId(intent: Intent?): Int {
        if (intent == null) return SubscriptionManager.INVALID_SUBSCRIPTION_ID
        val keys =
            listOf(
                SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
                Telephony.Sms.SUBSCRIPTION_ID,
                EXTRA_LEGACY_SUBSCRIPTION,
            )
        for (key in keys) {
            if (intent.hasExtra(key)) {
                val value = intent.getIntExtra(key, SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                if (value != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    return value
                }
            }
        }
        return SubscriptionManager.INVALID_SUBSCRIPTION_ID
    }

    fun formatSimBadgeLabel(subId: Int): String? {
        if (subId < 0) return null
        return when (subId) {
            0, 1 -> "SIM 1"
            2 -> "SIM 2"
            else -> "SIM ${((subId - 1) % 2) + 1}"
        }
    }
}

/**
 * Parses `sms:`, `smsto:`, `mms:`, and `mmsto:` URIs plus `Intent.EXTRA_TEXT`, `sms_body`,
 * and opaque URI `?body=` query parameters for `ComposeSmsEntryActivity` and
 * `HeadlessSmsSendService`.
 */
object ComposeSmsUriParser {
    private val SUPPORTED_SCHEMES = setOf("sms", "smsto", "mms", "mmsto")
    const val EXTRA_SMS_BODY = "sms_body"
    const val EXTRA_ADDRESS = "address"

    fun isSupportedScheme(uri: Uri?): Boolean {
        val scheme = uri?.scheme?.lowercase(Locale.ROOT) ?: return false
        return scheme in SUPPORTED_SCHEMES
    }

    fun extractRecipients(uri: Uri?): List<String> {
        if (!isSupportedScheme(uri) || uri == null) return emptyList()
        val rawPart = uri.encodedSchemeSpecificPart ?: uri.schemeSpecificPart ?: return emptyList()
        val withoutSlashes = rawPart.removePrefix("//")
        val addressSegment = withoutSlashes.substringBefore('?')
        val decoded = Uri.decode(addressSegment).orEmpty()
        return splitRecipientTokens(decoded)
    }

    fun extractQueryBody(uri: Uri?): String? {
        if (!isSupportedScheme(uri) || uri == null) return null
        val rawPart = uri.encodedSchemeSpecificPart ?: uri.schemeSpecificPart ?: return null
        if ('?' !in rawPart) return null
        val rawQuery = rawPart.substringAfter('?')
        if (rawQuery.isBlank()) return null
        val syntheticHierarchical = Uri.parse("sms://compose?$rawQuery")
        return syntheticHierarchical.getQueryParameter("body")
            ?: syntheticHierarchical.getQueryParameter(EXTRA_SMS_BODY)
    }

    fun parseComposeIntent(intent: Intent?): ComposeDraftPayload {
        if (intent == null) return ComposeDraftPayload(recipients = "", body = "")

        val uriRecipients = extractRecipients(intent.data)
        val fallbackRecipients =
            if (uriRecipients.isEmpty()) {
                val addressExtra = intent.getStringExtra(EXTRA_ADDRESS).orEmpty()
                val arrayExtra = intent.getStringArrayExtra(Intent.EXTRA_EMAIL)?.toList().orEmpty()
                (splitRecipientTokens(addressExtra) + arrayExtra.flatMap(::splitRecipientTokens))
                    .distinct()
            } else {
                uriRecipients
            }

        val bodyFromExtraText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val bodyFromSmsBody = intent.getStringExtra(EXTRA_SMS_BODY)
        val bodyFromUriQuery = extractQueryBody(intent.data)

        val resolvedBody =
            when {
                !bodyFromExtraText.isNullOrEmpty() -> bodyFromExtraText
                !bodyFromSmsBody.isNullOrEmpty() -> bodyFromSmsBody
                !bodyFromUriQuery.isNullOrEmpty() -> bodyFromUriQuery
                bodyFromExtraText != null -> bodyFromExtraText
                bodyFromSmsBody != null -> bodyFromSmsBody
                else -> ""
            }

        return ComposeDraftPayload(
            recipients = fallbackRecipients.joinToString(", "),
            body = resolvedBody,
        )
    }

    private fun splitRecipientTokens(raw: String): List<String> =
        raw
            .split(',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}
