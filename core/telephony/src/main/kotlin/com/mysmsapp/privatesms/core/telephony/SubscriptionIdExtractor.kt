package com.mysmsapp.privatesms.core.telephony

import android.content.Intent
import android.net.Uri
import android.os.Build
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

    /**
     * Resolves [subId] against [activeSims] from `SubscriptionManager` without relying on
     * `subId % 2` heuristics. Returns `null` for invalid subscription IDs (`< 0` or
     * [SubscriptionManager.INVALID_SUBSCRIPTION_ID]) or inactive/removed SIMs.
     */
    fun resolveActiveSimSlot(
        subId: Int,
        activeSims: Collection<ActiveSimSlot>,
    ): ActiveSimSlot? {
        if (subId < 0 || subId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) return null
        return activeSims.firstOrNull { it.subscriptionId == subId }
    }

    /**
     * Resolves the 1-based physical SIM slot number (`simSlotIndex + 1`) for [subId] from
     * [activeSims], returning `null` when [subId] is invalid or no longer active.
     */
    fun resolveActiveSimSlotNumber(
        subId: Int,
        activeSims: Collection<ActiveSimSlot>,
    ): Int? = resolveActiveSimSlot(subId, activeSims)?.slotNumber

    /**
     * Formats a SIM badge label (`"SIM 1"`, `"SIM 2"`, or `"SIM 1 · Carrier"` when [includeCarrier]
     * is `true`) strictly from [activeSims] metadata. Returns `null` instead of guessing a slot
     * number when [subId] is invalid or absent from [activeSims].
     */
    fun resolveActiveSimBadgeLabel(
        subId: Int,
        activeSims: Collection<ActiveSimSlot>,
        includeCarrier: Boolean = false,
    ): String? {
        val slot = resolveActiveSimSlot(subId, activeSims) ?: return null
        return if (includeCarrier) {
            slot.chipLabel
        } else {
            "SIM ${slot.slotNumber}"
        }
    }

    /**
     * Formats a SIM badge label using [activeSimProvider], handling missing `READ_PHONE_STATE`
     * permissions, removed SIMs, and invalid subscription IDs gracefully by returning `null`.
     */
    fun resolveActiveSimBadgeLabel(
        subId: Int,
        activeSimProvider: ActiveSimProvider,
        includeCarrier: Boolean = false,
    ): String? {
        if (!activeSimProvider.hasReadPhoneStatePermission()) return null
        return resolveActiveSimBadgeLabel(
            subId = subId,
            activeSims = activeSimProvider.getActiveSims(),
            includeCarrier = includeCarrier,
        )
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

    /**
     * Extracts, validates (`content://` scheme with non-blank authority), and deduplicates
     * (preserving encounter order) attachment URIs from `Intent.EXTRA_STREAM` (single or
     * multiple) and `intent.clipData` across `ACTION_SEND`, `ACTION_SEND_MULTIPLE`,
     * `ACTION_SENDTO`, and `mms:` / `mmsto:` intents.
     */
    fun parseComposeAttachmentUris(intent: Intent?): List<String> {
        if (intent == null) return emptyList()
        val uris = LinkedHashSet<String>()

        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            extractStreamUriList(intent).forEach { addIfValidAttachmentUri(uris, it) }
            extractSingleStreamUri(intent)?.let { addIfValidAttachmentUri(uris, it) }
        } else {
            extractSingleStreamUri(intent)?.let { addIfValidAttachmentUri(uris, it) }
            extractStreamUriList(intent).forEach { addIfValidAttachmentUri(uris, it) }
        }

        val clipData = intent.clipData
        if (clipData != null) {
            for (index in 0 until clipData.itemCount) {
                clipData.getItemAt(index)?.uri?.let { addIfValidAttachmentUri(uris, it) }
            }
        }
        return uris.toList()
    }

    private fun extractSingleStreamUri(intent: Intent): Uri? =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            }
        }.getOrNull()

    private fun extractStreamUriList(intent: Intent): List<Uri> =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            }
        }.getOrNull()
            ?.filterNotNull()
            .orEmpty()

    private fun addIfValidAttachmentUri(
        target: MutableSet<String>,
        uri: Uri,
    ) {
        val raw = uri.toString().trim()
        if (raw.isEmpty()) return
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return
        if (scheme != SAFE_ATTACHMENT_SCHEME) return
        if (uri.authority.isNullOrBlank()) return
        target.add(raw)
    }

    private const val SAFE_ATTACHMENT_SCHEME = "content"

    private fun splitRecipientTokens(raw: String): List<String> =
        raw
            .split(',', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}
