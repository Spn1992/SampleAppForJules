package com.mysmsapp.privatesms.core.telephony

import android.content.Intent
import android.telephony.SubscriptionManager
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class SmsIntentPayload(
    val scheme: String,
    val recipients: List<String>,
    val recipientKey: String,
    val recipientsDisplay: String,
    val bodyText: String,
    val subscriptionId: Int,
)

/**
 * Extracts recipient addresses, scheme, subscription ID, and draft body text from
 * `sms:`, `smsto:`, `mms:`, and `mmsto:` intents (`ACTION_SEND`, `ACTION_SENDTO`,
 * and `ACTION_RESPOND_VIA_MESSAGE`).
 *
 * Parses `Uri.schemeSpecificPart` directly rather than calling `Uri.getQueryParameter`,
 * because `smsto:1909?body=...` is an opaque URI on Android where `getQueryParameter`
 * throws [UnsupportedOperationException].
 */
object SmsIntentPayloadParser {

    private val SUPPORTED_SCHEMES = setOf("sms", "smsto", "mms", "mmsto")

    fun parse(intent: Intent?): SmsIntentPayload? {
        if (intent == null) return null

        val dataUri = intent.data
        val rawScheme = dataUri?.scheme?.lowercase(Locale.ROOT)
        if (rawScheme != null && rawScheme !in SUPPORTED_SCHEMES) {
            return null
        }
        val effectiveScheme = rawScheme ?: "smsto"

        val ssp = dataUri?.encodedSchemeSpecificPart ?: dataUri?.schemeSpecificPart.orEmpty()
        val cleanedSsp = ssp.removePrefix("//")
        val recipientPart = cleanedSsp.substringBefore('?')
        val queryPart = cleanedSsp.substringAfter('?', missingDelimiterValue = "")

        val uriRecipients = recipientPart
            .split(';', ',')
            .map { decodePercent(it).trim() }
            .filter { it.isNotEmpty() }

        val extraAddresses = buildList {
            intent.getStringExtra("address")?.let(::add)
            intent.getStringArrayExtra(Intent.EXTRA_EMAIL)?.let(::addAll)
        }
            .flatMap { it.split(';', ',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val recipients = (uriRecipients + extraAddresses).distinct()

        val uriBody = parseQueryParam(queryPart, "body")
        val smsBodyExtra = intent.getCharSequenceExtra("sms_body")?.toString()
        val extraText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()

        val resolvedBody = when {
            !smsBodyExtra.isNullOrEmpty() -> smsBodyExtra
            !extraText.isNullOrEmpty() -> extraText
            !uriBody.isNullOrEmpty() -> uriBody
            else -> ""
        }

        if (rawScheme == null && recipients.isEmpty() && resolvedBody.isEmpty()) {
            return null
        }

        val subId = intent.getIntExtra(
            SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
            intent.getIntExtra("subscription", -1),
        )

        val canonicalKey = if (recipients.isEmpty()) {
            "__draft_unaddressed__"
        } else {
            recipients.map { normalizeRecipientKeyToken(it) }.sorted().joinToString(";")
        }

        return SmsIntentPayload(
            scheme = effectiveScheme,
            recipients = recipients,
            recipientKey = canonicalKey,
            recipientsDisplay = recipients.joinToString(", "),
            bodyText = resolvedBody,
            subscriptionId = subId,
        )
    }

    private fun parseQueryParam(rawQuery: String, targetKey: String): String? {
        if (rawQuery.isEmpty()) return null
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val key = decodePercent(pair.substringBefore('='))
            if (key.equals(targetKey, ignoreCase = true)) {
                val value = pair.substringAfter('=', missingDelimiterValue = "")
                return decodePercent(value)
            }
        }
        return null
    }

    private fun decodePercent(input: String): String =
        try {
            // Preserve '+' inside international phone numbers like +919876543210
            val plusProtected = input.replace("+", "%2B")
            URLDecoder.decode(plusProtected, StandardCharsets.UTF_8.name())
        } catch (_: IllegalArgumentException) {
            input
        }

    private fun normalizeRecipientKeyToken(raw: String): String {
        val trimmed = raw.trim()
        val compactDigits = trimmed.replace(Regex("[\\s()-]"), "")
        return if (compactDigits.any { it.isLetter() }) {
            trimmed.uppercase(Locale.ROOT)
        } else {
            compactDigits
        }
    }
}
