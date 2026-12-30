@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.inbox

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.util.LruCache
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.common.UrlSafetyEngine
import com.mysmsapp.privatesms.core.designsystem.component.UrlSafetyDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.component.UrlSafetyWarningChip
import java.util.Locale
import com.mysmsapp.privatesms.core.common.UrlRiskSignal as CoreUrlRiskSignal
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR
import com.mysmsapp.privatesms.core.designsystem.component.UrlSafetyConfirmationDialog as SharedUrlSafetyConfirmationDialog

internal enum class DetectedLinkKind {
    URL,
    PHONE,
    EMAIL,
}

internal data class DetectedLinkSpan(
    val start: Int,
    val end: Int,
    val rawText: String,
    val normalizedTarget: String,
    val kind: DetectedLinkKind,
)

internal typealias UrlRiskSignal = CoreUrlRiskSignal

@StringRes
private fun UrlRiskSignal.labelResId(): Int =
    when (this) {
        UrlRiskSignal.INSECURE_HTTP -> DesignSystemR.string.url_risk_insecure_http
        UrlRiskSignal.IP_HOST -> DesignSystemR.string.url_risk_ip_host
        UrlRiskSignal.PUNYCODE_HOST -> DesignSystemR.string.url_risk_punycode_host
        UrlRiskSignal.HOMOGLYPH_HOST -> DesignSystemR.string.url_risk_homoglyph_host
        UrlRiskSignal.USERINFO_SPOOF -> DesignSystemR.string.url_risk_userinfo_spoof
        UrlRiskSignal.URL_SHORTENER -> DesignSystemR.string.url_risk_shortener
        UrlRiskSignal.APK_DOWNLOAD -> DesignSystemR.string.url_risk_apk_download
    }

internal enum class UrlContextReason(
    @StringRes val labelResId: Int,
) {
    UNSAVED_SENDER(R.string.inbox_url_context_unsaved_sender),
    OTP_MESSAGE(R.string.inbox_url_context_otp_message),
    PHISHING_ALERT(R.string.inbox_url_context_phishing_alert),
    SPAM_THREAD(R.string.inbox_url_context_spam_thread),
    MALFORMED_URL(R.string.inbox_url_context_malformed_url),
}

internal data class UrlSafetyAssessment(
    val normalizedUrl: String,
    val displayUrl: String,
    val riskSignals: List<UrlRiskSignal>,
    val requiresConfirmation: Boolean,
    val contextReasons: List<UrlContextReason>,
    val destinationHost: String = "",
    val kind: DetectedLinkKind = DetectedLinkKind.URL,
)

internal object ConversationLinkDetector {
    private const val MAX_LINK_CACHE_ENTRIES = 256

    private val linkCache = LruCache<String, List<DetectedLinkSpan>>(MAX_LINK_CACHE_ENTRIES)

    private val emailRegex =
        Regex(
            pattern = """(?i)\b[a-z0-9._%+\-]+@[a-z0-9.\-]+\.[a-z]{2,}\b""",
        )

    // Matches realistic phone numbers (at least 7 digits, up to 15 digits) while excluding
    // 4-6 digit OTPs, currency amounts, and dates.
    private val phoneRegex =
        Regex(
            pattern = """(?<![\w@/.+])(\+?\d[\d\s\-().]{6,19}\d)(?![\w@/])""",
        )

    fun lookupCachedLinks(text: String): List<DetectedLinkSpan>? {
        if (text.isBlank()) return emptyList()
        return linkCache.get(text)
    }

    internal fun clearCacheForTesting() {
        linkCache.evictAll()
    }

    fun detectLinks(text: String): List<DetectedLinkSpan> {
        if (text.isBlank()) return emptyList()
        linkCache.get(text)?.let { return it }
        val spans = ArrayList<DetectedLinkSpan>()
        collectUrlSpans(text, spans)
        collectEmailSpans(text, spans)
        collectPhoneSpans(text, spans)
        spans.sortBy { it.start }
        val result = if (spans.isEmpty()) emptyList() else spans
        linkCache.put(text, result)
        return result
    }

    fun detectUrlLinks(text: String): List<DetectedLinkSpan> {
        if (text.isBlank()) return emptyList()
        val spans = ArrayList<DetectedLinkSpan>()
        collectUrlSpans(text, spans)
        return spans
    }

    private fun collectUrlSpans(
        text: String,
        spans: MutableList<DetectedLinkSpan>,
    ) {
        for (match in UrlSafetyEngine.urlRegex.findAll(text)) {
            val trimmedEnd =
                UrlSafetyEngine.trimTrailingPunctuation(text, match.range.first, match.range.last + 1)
            if (trimmedEnd <= match.range.first) continue
            val raw = text.substring(match.range.first, trimmedEnd)
            val normalized = UrlSafetyEngine.normalizeUrlCandidate(raw)
            spans +=
                DetectedLinkSpan(
                    start = match.range.first,
                    end = trimmedEnd,
                    rawText = raw,
                    normalizedTarget = normalized,
                    kind = DetectedLinkKind.URL,
                )
        }
    }

    private fun collectEmailSpans(
        text: String,
        spans: MutableList<DetectedLinkSpan>,
    ) {
        for (match in emailRegex.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            if (overlapsAny(spans, start, end)) continue
            val raw = text.substring(start, end)
            spans +=
                DetectedLinkSpan(
                    start = start,
                    end = end,
                    rawText = raw,
                    normalizedTarget = raw,
                    kind = DetectedLinkKind.EMAIL,
                )
        }
    }

    private fun collectPhoneSpans(
        text: String,
        spans: MutableList<DetectedLinkSpan>,
    ) {
        for (match in phoneRegex.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            if (overlapsAny(spans, start, end)) continue
            val raw = text.substring(start, end).trim()
            val digitsOnly = raw.filter(Char::isDigit)
            if (digitsOnly.length !in 7..15 || looksLikeDateOrTime(raw)) continue
            val normalized =
                buildString {
                    if (raw.startsWith("+")) append('+')
                    append(digitsOnly)
                }
            spans +=
                DetectedLinkSpan(
                    start = start,
                    end = end,
                    rawText = raw,
                    normalizedTarget = normalized,
                    kind = DetectedLinkKind.PHONE,
                )
        }
    }

    fun assessUrlSafety(
        url: String,
        isSavedContact: Boolean,
        isOtpMessage: Boolean,
        hasPhishingBanner: Boolean,
        isSpamThread: Boolean = false,
    ): UrlSafetyAssessment =
        assessLinkSafety(
            target = url,
            kind = DetectedLinkKind.URL,
            isSavedContact = isSavedContact,
            isOtpMessage = isOtpMessage,
            hasPhishingBanner = hasPhishingBanner,
            isSpamThread = isSpamThread,
        )

    @Suppress("LongParameterList")
    fun assessLinkSafety(
        target: String,
        kind: DetectedLinkKind,
        isSavedContact: Boolean,
        isOtpMessage: Boolean,
        hasPhishingBanner: Boolean,
        isSpamThread: Boolean = false,
    ): UrlSafetyAssessment =
        when (kind) {
            DetectedLinkKind.URL ->
                assessUrlTarget(
                    url = target,
                    isSavedContact = isSavedContact,
                    isOtpMessage = isOtpMessage,
                    hasPhishingBanner = hasPhishingBanner,
                    isSpamThread = isSpamThread,
                )

            DetectedLinkKind.PHONE -> {
                val normalized = target.trim()
                val contextReasons =
                    collectUrlContextReasons(
                        isSavedContact = isSavedContact,
                        isOtpMessage = isOtpMessage,
                        hasPhishingBanner = hasPhishingBanner,
                        isSpamThread = isSpamThread,
                        isStrictlyValidUrl = true,
                    )
                UrlSafetyAssessment(
                    normalizedUrl = normalized,
                    displayUrl = normalized,
                    riskSignals = emptyList(),
                    requiresConfirmation = contextReasons.isNotEmpty(),
                    contextReasons = contextReasons,
                    destinationHost = "",
                    kind = DetectedLinkKind.PHONE,
                )
            }

            DetectedLinkKind.EMAIL -> {
                val normalized = target.trim()
                val domain = normalized.substringAfterLast('@', missingDelimiterValue = "").trim().lowercase(Locale.ROOT)
                val signals = UrlSafetyEngine.collectDomainSpoofSignals(domain)
                val contextReasons =
                    collectUrlContextReasons(
                        isSavedContact = isSavedContact,
                        isOtpMessage = isOtpMessage,
                        hasPhishingBanner = hasPhishingBanner,
                        isSpamThread = isSpamThread,
                        isStrictlyValidUrl = true,
                    )
                UrlSafetyAssessment(
                    normalizedUrl = normalized,
                    displayUrl = normalized,
                    riskSignals = signals,
                    requiresConfirmation = contextReasons.isNotEmpty() || signals.isNotEmpty(),
                    contextReasons = contextReasons,
                    destinationHost = domain,
                    kind = DetectedLinkKind.EMAIL,
                )
            }
        }

    private fun assessUrlTarget(
        url: String,
        isSavedContact: Boolean,
        isOtpMessage: Boolean,
        hasPhishingBanner: Boolean,
        isSpamThread: Boolean,
    ): UrlSafetyAssessment {
        val parsedUrl = UrlSafetyEngine.parseWithFallback(url)
        val signals = UrlSafetyEngine.collectRiskSignals(parsedUrl)
        val contextReasons =
            collectUrlContextReasons(
                isSavedContact = isSavedContact,
                isOtpMessage = isOtpMessage,
                hasPhishingBanner = hasPhishingBanner,
                isSpamThread = isSpamThread,
                isStrictlyValidUrl = parsedUrl.isStrictlyValid,
            )
        val decodedDisplay = parsedUrl.decodeDisplayUrl()

        return UrlSafetyAssessment(
            normalizedUrl = parsedUrl.normalizedUrl,
            displayUrl = decodedDisplay,
            riskSignals = signals,
            requiresConfirmation = contextReasons.isNotEmpty() || signals.isNotEmpty(),
            contextReasons = contextReasons,
            destinationHost = parsedUrl.host,
            kind = DetectedLinkKind.URL,
        )
    }

    private fun collectUrlContextReasons(
        isSavedContact: Boolean,
        isOtpMessage: Boolean,
        hasPhishingBanner: Boolean,
        isSpamThread: Boolean,
        isStrictlyValidUrl: Boolean,
    ): List<UrlContextReason> =
        buildList {
            if (!isSavedContact) {
                add(UrlContextReason.UNSAVED_SENDER)
            }
            if (isOtpMessage) {
                add(UrlContextReason.OTP_MESSAGE)
            }
            if (hasPhishingBanner) {
                add(UrlContextReason.PHISHING_ALERT)
            }
            if (isSpamThread) {
                add(UrlContextReason.SPAM_THREAD)
            }
            if (!isStrictlyValidUrl) {
                add(UrlContextReason.MALFORMED_URL)
            }
        }
}

private val dateLikeCandidateRegex = Regex("""^\d{2,4}[-/]\d{1,2}[-/]\d{1,4}(?:\s+\d{1,2})?$""")

private fun looksLikeDateOrTime(candidate: String): Boolean {
    if (candidate.startsWith("+")) return false
    return dateLikeCandidateRegex.matches(candidate)
}

private fun overlapsAny(
    existing: List<DetectedLinkSpan>,
    start: Int,
    end: Int,
): Boolean = existing.any { span -> start < span.end && end > span.start }

@Immutable
internal data class MessageBodyHighlightColors(
    val linkColor: Color,
    val searchHighlightBackground: Color,
    val searchHighlightContent: Color,
)

@Immutable
internal data class MessageLinkCallbacks(
    val onUrlClick: (String) -> Unit,
    val onPhoneClick: (String) -> Unit,
    val onEmailClick: (String) -> Unit,
)

internal fun buildMessageBodyAnnotatedString(
    body: String,
    searchQuery: String,
    highlightColors: MessageBodyHighlightColors,
    callbacks: MessageLinkCallbacks,
    links: List<DetectedLinkSpan> = ConversationLinkDetector.detectLinks(body),
): AnnotatedString =
    buildAnnotatedString {
        append(body)

        val linkStyles =
            TextLinkStyles(
                style =
                    SpanStyle(
                        color = highlightColors.linkColor,
                        textDecoration = TextDecoration.Underline,
                        fontWeight = FontWeight.Medium,
                    ),
            )
        for (span in links) {
            val annotation =
                LinkAnnotation.Clickable(
                    tag = "${span.kind.name}:${span.normalizedTarget}",
                    styles = linkStyles,
                    linkInteractionListener = {
                        when (span.kind) {
                            DetectedLinkKind.URL -> callbacks.onUrlClick(span.normalizedTarget)
                            DetectedLinkKind.PHONE -> callbacks.onPhoneClick(span.normalizedTarget)
                            DetectedLinkKind.EMAIL -> callbacks.onEmailClick(span.normalizedTarget)
                        }
                    },
                )
            addLink(annotation, start = span.start, end = span.end)
        }

        val trimmedQuery = searchQuery.trim()
        if (trimmedQuery.isNotEmpty()) {
            val lowerBody = body.lowercase(Locale.ROOT)
            val lowerQuery = trimmedQuery.lowercase(Locale.ROOT)
            var searchIndex = lowerBody.indexOf(lowerQuery, startIndex = 0)
            while (searchIndex >= 0) {
                val endIndex = (searchIndex + lowerQuery.length).coerceAtMost(body.length)
                addStyle(
                    style =
                        SpanStyle(
                            background = highlightColors.searchHighlightBackground,
                            color = highlightColors.searchHighlightContent,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    start = searchIndex,
                    end = endIndex,
                )
                searchIndex = lowerBody.indexOf(lowerQuery, startIndex = endIndex)
            }
        }
    }

@Composable
internal fun UrlSafetyConfirmationDialog(
    assessment: UrlSafetyAssessment,
    onOpenInBrowser: () -> Unit,
    onCopyLink: () -> Unit,
    onDismiss: () -> Unit,
) {
    val copy = LinkSafetyDialogCopy.forKind(assessment.kind)
    val warningResIds =
        assessment.riskSignals.map(UrlRiskSignal::labelResId) +
            assessment.contextReasons.map(UrlContextReason::labelResId)
    SharedUrlSafetyConfirmationDialog(
        title = stringResource(copy.titleResId),
        body = stringResource(copy.bodyResId),
        displayUrl = assessment.displayUrl,
        destinationHost = assessment.destinationHost,
        destinationHostLabel = stringResource(copy.destinationHostLabelResId),
        highlightHostAsError = UrlSafetyEngine.hasSpoofingSignal(assessment.riskSignals),
        warningChips = warningResIds.map { resId -> UrlSafetyWarningChip(label = stringResource(resId)) },
        testTags =
            UrlSafetyDialogTestTags(
                dialog = "conversation_url_safety_dialog",
                destinationHost = "conversation_url_safety_destination_host",
                fullUrl = "conversation_url_safety_full_url",
            ),
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = onOpenInBrowser,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("conversation_url_safety_open"),
            ) {
                Text(stringResource(copy.openLabelResId))
            }
        },
        neutralButton = {
            TextButton(
                onClick = onCopyLink,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("conversation_url_safety_copy"),
            ) {
                Text(stringResource(copy.copyLabelResId))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("conversation_url_safety_cancel"),
            ) {
                Text(stringResource(R.string.inbox_url_safety_cancel))
            }
        },
    )
}

internal fun launchDialerIntent(
    context: Context,
    phoneNumber: String,
): String? {
    val intent =
        Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phoneNumber.trim(), null)).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    return startExternalIntentSafely(
        context,
        intent,
        context.getString(R.string.inbox_intent_error_no_dialer),
    )
}

internal fun launchOpenUrlIntent(
    context: Context,
    url: String,
): String? {
    val normalized = UrlSafetyEngine.normalizeUrlCandidate(url)
    val intent =
        Intent(Intent.ACTION_VIEW, normalized.toUri()).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    return startExternalIntentSafely(
        context,
        intent,
        context.getString(R.string.inbox_intent_error_no_browser),
    )
}

internal fun launchSendEmailIntent(
    context: Context,
    emailAddress: String,
): String? {
    val intent =
        Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", emailAddress.trim(), null)).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    return startExternalIntentSafely(
        context,
        intent,
        context.getString(R.string.inbox_intent_error_no_email),
    )
}

internal fun launchOpenOrAddContactIntent(
    context: Context,
    phoneNumber: String,
    contactLookupKey: String?,
): String? {
    val intent =
        if (!contactLookupKey.isNullOrBlank()) {
            Intent(
                Intent.ACTION_VIEW,
                Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_LOOKUP_URI, Uri.encode(contactLookupKey)),
            )
        } else {
            Intent(ContactsContract.Intents.Insert.ACTION).apply {
                type = ContactsContract.RawContacts.CONTENT_TYPE
                putExtra(ContactsContract.Intents.Insert.PHONE, phoneNumber.trim())
            }
        }.apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    return startExternalIntentSafely(
        context,
        intent,
        context.getString(R.string.inbox_intent_error_no_contacts),
    )
}

internal fun createAddToCalendarIntent(
    context: Context,
    event: ExtractedCalendarEvent,
): Intent =
    Intent(Intent.ACTION_INSERT).apply {
        data = CalendarContract.Events.CONTENT_URI
        putExtra(CalendarContract.Events.TITLE, event.title)
        putExtra(CalendarContract.Events.DESCRIPTION, event.description)
        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.startEpochMillis)
        putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.endEpochMillis)
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

internal fun launchAddToCalendarIntent(
    context: Context,
    event: ExtractedCalendarEvent,
): String? =
    startExternalIntentSafely(
        context = context,
        intent = createAddToCalendarIntent(context, event),
        fallbackErrorMessage = context.getString(R.string.inbox_intent_error_no_calendar),
    )

internal fun createOpenInMapsIntent(
    context: Context,
    addressQuery: String,
): Intent {
    val encodedQuery = Uri.encode(addressQuery.trim())
    return Intent(Intent.ACTION_VIEW, "geo:0,0?q=$encodedQuery".toUri()).apply {
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

internal fun launchOpenInMapsIntent(
    context: Context,
    addressQuery: String,
): String? =
    startExternalIntentSafely(
        context = context,
        intent = createOpenInMapsIntent(context, addressQuery),
        fallbackErrorMessage = context.getString(R.string.inbox_intent_error_no_maps),
    )

private fun startExternalIntentSafely(
    context: Context,
    intent: Intent,
    fallbackErrorMessage: String,
): String? =
    try {
        context.startActivity(intent)
        null
    } catch (_: ActivityNotFoundException) {
        fallbackErrorMessage
    } catch (_: SecurityException) {
        fallbackErrorMessage
    }

private data class LinkSafetyDialogCopy(
    val titleResId: Int,
    val bodyResId: Int,
    val openLabelResId: Int,
    val copyLabelResId: Int,
    val destinationHostLabelResId: Int,
) {
    companion object {
        fun forKind(kind: DetectedLinkKind): LinkSafetyDialogCopy =
            when (kind) {
                DetectedLinkKind.URL ->
                    LinkSafetyDialogCopy(
                        titleResId = R.string.inbox_url_safety_title,
                        bodyResId = R.string.inbox_url_safety_body,
                        openLabelResId = R.string.inbox_url_safety_open,
                        copyLabelResId = R.string.inbox_url_safety_copy,
                        destinationHostLabelResId = DesignSystemR.string.url_safety_destination_host_label,
                    )

                DetectedLinkKind.PHONE ->
                    LinkSafetyDialogCopy(
                        titleResId = R.string.inbox_phone_safety_title,
                        bodyResId = R.string.inbox_phone_safety_body,
                        openLabelResId = R.string.inbox_phone_safety_open,
                        copyLabelResId = R.string.inbox_phone_safety_copy,
                        destinationHostLabelResId = DesignSystemR.string.url_safety_destination_host_label,
                    )

                DetectedLinkKind.EMAIL ->
                    LinkSafetyDialogCopy(
                        titleResId = R.string.inbox_email_safety_title,
                        bodyResId = R.string.inbox_email_safety_body,
                        openLabelResId = R.string.inbox_email_safety_open,
                        copyLabelResId = R.string.inbox_email_safety_copy,
                        destinationHostLabelResId = R.string.inbox_email_safety_destination_host_label,
                    )
            }
    }
}
